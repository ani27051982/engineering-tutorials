//! A **simulated** flash tier behind the memory cache.
//!
//! No SSD is involved: entries stay in this process's memory. What is real
//! is the accounting that decides whether a flash cache is viable: which
//! items are written, how many bytes, and what a write budget refuses.
//!
//! Flash is cheaper than memory per byte but wears out by being written, so
//! the tier is an append log with first-in, first-out eviction, and an
//! [`Admission`] rule decides which items leaving memory are worth a write.
//! On top of any rule a **write budget** in bytes per day can be set. It is
//! a token bucket, not a daily counter: with a plain counter one nightly
//! scan could spend the whole day's allowance.
//!
//! Author: Animesh Kumar Dubey

use crate::list::List;
use crate::policy::Item;
use crate::rng::{IdMap, SplitMix64};
use std::collections::HashSet;

/// Microseconds in a day.
pub const DAY_US: u64 = 86_400_000_000;

/// Which items that leave memory are written to flash.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Admission {
    /// Every one.
    All,
    /// Each with this probability, in percent.
    Random(u8),
    /// Not the first time an item leaves memory, only if it comes again
    /// while its key is still remembered.
    RejectFirst,
    /// Only items that were read again while they were in memory.
    Reread,
}

impl Admission {
    /// The name used in reports.
    pub fn label(self) -> String {
        match self {
            Admission::All => "all".into(),
            Admission::Random(p) => format!("random-{p}"),
            Admission::RejectFirst => "reject-first".into(),
            Admission::Reread => "reread".into(),
        }
    }

    /// The rule called `name`: `all`, `random-<percent>`, `reject-first` or
    /// `reread`.
    pub fn parse(name: &str) -> Option<Admission> {
        match name {
            "all" => Some(Admission::All),
            "reject-first" => Some(Admission::RejectFirst),
            "reread" => Some(Admission::Reread),
            _ => {
                let p = name.strip_prefix("random-")?.parse().ok()?;
                (p <= 100).then_some(Admission::Random(p))
            }
        }
    }
}

/// The size and rules of the tier.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FlashConfig {
    /// Bytes it can hold.
    pub capacity: u64,
    /// Which items are written.
    pub admission: Admission,
    /// Bytes that may be written per day, if limited.
    pub budget_per_day: Option<u64>,
    /// Keys [`Admission::RejectFirst`] remembers per generation.
    pub remember: usize,
}

/// What happened to an item offered to flash.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Offer {
    /// It was written.
    Written,
    /// Flash still has it from an earlier write, so no write is needed.
    AlreadyThere,
    /// The admission rule said no.
    Refused,
    /// The rule said yes, the write budget said no.
    OverBudget,
    /// The tier is down.
    Down,
    /// Larger than the whole tier.
    TooBig,
}

impl Offer {
    /// Every outcome, for the metrics.
    pub const ALL: [Offer; 6] = [
        Offer::Written,
        Offer::AlreadyThere,
        Offer::Refused,
        Offer::OverBudget,
        Offer::Down,
        Offer::TooBig,
    ];

    /// The label value in `/metrics`.
    pub fn as_str(self) -> &'static str {
        match self {
            Offer::Written => "written",
            Offer::AlreadyThere => "already_there",
            Offer::Refused => "refused",
            Offer::OverBudget => "over_budget",
            Offer::Down => "down",
            Offer::TooBig => "too_big",
        }
    }
}

/// Keys seen lately, in two generations: when the current one is full it
/// becomes the previous one. That bounds the memory without timestamps.
#[derive(Debug, Default)]
struct Seen {
    current: HashSet<u64>,
    previous: HashSet<u64>,
}

impl Seen {
    /// Whether `key` was seen before; remembers it either way.
    fn check(&mut self, key: u64, limit: usize) -> bool {
        let known = self.previous.contains(&key) || self.current.contains(&key);
        if self.current.len() >= limit {
            self.previous = std::mem::take(&mut self.current);
        }
        self.current.insert(key);
        known
    }
}

/// A token bucket in exact integers: credit is kept in bytes x microseconds
/// per day, so no rounding is lost between two close calls.
#[derive(Debug)]
struct Budget {
    per_day: u64,
    credit: u128,
    last_us: u64,
}

impl Budget {
    /// The bucket holds at most one hour of writes and starts full.
    fn new(per_day: u64) -> Self {
        Budget {
            per_day,
            credit: Self::full(per_day),
            last_us: 0,
        }
    }

    fn full(per_day: u64) -> u128 {
        u128::from(per_day) * u128::from(DAY_US / 24)
    }

    fn take(&mut self, bytes: u64, now_us: u64) -> bool {
        let passed = now_us.saturating_sub(self.last_us);
        self.last_us = self.last_us.max(now_us);
        let earned = u128::from(self.per_day) * u128::from(passed);
        self.credit = (self.credit + earned).min(Self::full(self.per_day));
        let price = u128::from(bytes) * u128::from(DAY_US);
        let enough = self.credit >= price;
        if enough {
            self.credit -= price;
        }
        enough
    }
}

/// The simulated flash tier, holding values of type `V`.
#[derive(Debug)]
pub struct Flash<V> {
    cfg: FlashConfig,
    up: bool,
    log: List,
    index: IdMap<u64, (usize, V)>,
    seen: Seen,
    budget: Option<Budget>,
    coin: SplitMix64,
    written_bytes: u64,
    offers: [u64; Offer::ALL.len()],
}

impl<V: Clone> Flash<V> {
    /// An empty tier.
    pub fn new(cfg: FlashConfig) -> Self {
        Flash {
            cfg,
            up: true,
            log: List::default(),
            index: IdMap::default(),
            seen: Seen::default(),
            budget: cfg.budget_per_day.map(Budget::new),
            coin: SplitMix64::new(0xF1A5),
            written_bytes: 0,
            offers: [0; Offer::ALL.len()],
        }
    }

    /// The configuration.
    pub fn config(&self) -> &FlashConfig {
        &self.cfg
    }

    /// Whether the tier answers.
    pub fn is_up(&self) -> bool {
        self.up
    }

    /// Bytes held.
    pub fn used(&self) -> u64 {
        self.log.bytes()
    }

    /// Bytes written since the start: what wears the device.
    pub fn written_bytes(&self) -> u64 {
        self.written_bytes
    }

    /// How many offers ended in `o`.
    pub fn offers(&self, o: Offer) -> u64 {
        self.offers[o as usize]
    }

    /// Read `key`.
    pub fn get(&self, key: u64) -> Option<(Item, V)> {
        let (i, v) = self.index.get(&key)?;
        Some((self.log.item(*i), v.clone()))
    }

    /// An item leaves memory. `reread` tells whether it was read again
    /// while it was there.
    pub fn offer(&mut self, item: Item, value: V, reread: bool, now_us: u64) -> Offer {
        let outcome = self.decide(item, reread, now_us);
        self.offers[outcome as usize] += 1;
        if outcome == Offer::Written {
            while self.used() + item.size > self.cfg.capacity {
                let oldest = self.log.tail().expect("a full log holds an item");
                let gone = self.log.remove(oldest);
                self.index.remove(&gone.key);
            }
            self.written_bytes += item.size;
            let i = self.log.push_head(item);
            self.index.insert(item.key, (i, value));
        }
        outcome
    }

    fn decide(&mut self, item: Item, reread: bool, now_us: u64) -> Offer {
        if !self.up {
            return Offer::Down;
        }
        if self.index.contains_key(&item.key) {
            return Offer::AlreadyThere;
        }
        if item.size > self.cfg.capacity {
            return Offer::TooBig;
        }
        let wanted = match self.cfg.admission {
            Admission::All => true,
            Admission::Random(p) => self.coin.chance(f64::from(p) / 100.0),
            Admission::RejectFirst => self.seen.check(item.key, self.cfg.remember),
            Admission::Reread => reread,
        };
        if !wanted {
            return Offer::Refused;
        }
        // Ask the budget last: only a write may spend it.
        let paid = match &mut self.budget {
            Some(b) => b.take(item.size, now_us),
            None => true,
        };
        if paid {
            Offer::Written
        } else {
            Offer::OverBudget
        }
    }

    /// Drop `key` (its row changed). Returns whether it was there.
    pub fn remove(&mut self, key: u64) -> bool {
        let found = self.index.remove(&key);
        found.map(|(i, _)| self.log.remove(i)).is_some()
    }

    /// The device fails: everything on it is gone.
    pub fn fail(&mut self) {
        self.up = false;
        self.log = List::default();
        self.index.clear();
    }

    /// An empty replacement device is in place.
    pub fn recover(&mut self) {
        self.up = true;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cfg(admission: Admission) -> FlashConfig {
        FlashConfig {
            capacity: 100,
            admission,
            budget_per_day: None,
            remember: 2,
        }
    }

    fn one(key: u64) -> Item {
        Item::new(key, 40, 1)
    }

    #[test]
    fn a_full_log_drops_its_oldest_item() {
        let mut f = Flash::new(cfg(Admission::All));
        for k in 1..=3 {
            assert_eq!(f.offer(one(k), k * 10, false, 0), Offer::Written);
        }
        assert_eq!((f.get(1), f.get(3)), (None, Some((one(3), 30))));
        assert_eq!((f.used(), f.written_bytes()), (80, 120));
        assert_eq!(f.offer(one(3), 30, false, 0), Offer::AlreadyThere);
        assert_eq!(f.written_bytes(), 120, "no second write");
        assert_eq!(f.offer(Item::new(9, 101, 1), 0, false, 0), Offer::TooBig);
        assert!(f.remove(3) && !f.remove(3));
        assert_eq!((f.used(), f.offers(Offer::Written)), (40, 3));
    }

    #[test]
    fn each_rule_admits_what_it_says() {
        let mut f = Flash::new(cfg(Admission::Reread));
        assert_eq!(f.offer(one(1), (), false, 0), Offer::Refused);
        assert_eq!(f.offer(one(1), (), true, 0), Offer::Written);

        let mut f = Flash::new(cfg(Admission::RejectFirst));
        assert_eq!(f.offer(one(1), (), true, 0), Offer::Refused);
        assert_eq!(f.offer(one(1), (), true, 0), Offer::Written);
        // Two generations of two keys: 5 is forgotten after 6, 7, 8, 9.
        for k in 5..=9 {
            assert_eq!(f.offer(one(k), (), true, 0), Offer::Refused);
        }
        assert_eq!(f.offer(one(5), (), true, 0), Offer::Refused);
        assert_eq!(f.offer(one(9), (), true, 0), Offer::Written);

        let mut f = Flash::new(cfg(Admission::Random(20)));
        let n = (0..10_000)
            .filter(|&k| f.offer(one(k), (), true, 0) == Offer::Written)
            .count();
        assert!((1_850..2_150).contains(&n), "{n} of 10,000 at 20%");
    }

    #[test]
    fn the_budget_refills_with_time_and_never_beyond_one_hour() {
        let mut f = Flash::new(FlashConfig {
            capacity: 1_000_000,
            budget_per_day: Some(24 * 100), // 100 bytes an hour
            ..cfg(Admission::All)
        });
        let hour = DAY_US / 24;
        assert_eq!(f.offer(one(1), (), true, 0), Offer::Written);
        assert_eq!(f.offer(one(2), (), true, 0), Offer::Written);
        assert_eq!(f.offer(one(3), (), true, 0), Offer::OverBudget);
        // 20 bytes left, 20 more after 12 minutes.
        assert_eq!(f.offer(one(3), (), true, hour / 5 - 1), Offer::OverBudget);
        assert_eq!(f.offer(one(3), (), true, hour / 5), Offer::Written);
        // A quiet day does not save up more than one hour of writes.
        let later = 30 * hour;
        let written = (10..20)
            .filter(|&k| f.offer(one(k), (), true, later) == Offer::Written)
            .count();
        assert_eq!(written, 2);
        // A clock that steps back earns nothing and breaks nothing.
        assert_eq!(f.offer(one(30), (), true, 0), Offer::OverBudget);
    }

    #[test]
    fn a_failed_device_is_empty_when_it_returns() {
        let mut f = Flash::new(cfg(Admission::All));
        f.offer(one(1), (), true, 0);
        f.fail();
        assert!(!f.is_up() && f.get(1).is_none() && f.used() == 0);
        assert_eq!(f.offer(one(2), (), true, 0), Offer::Down);
        f.recover();
        assert_eq!(f.offer(one(2), (), true, 0), Offer::Written);
        assert!(f.is_up() && f.get(1).is_none());
        assert_eq!(f.config().capacity, 100);
    }

    #[test]
    fn rule_names_round_trip() {
        for a in [
            Admission::All,
            Admission::Random(20),
            Admission::RejectFirst,
            Admission::Reread,
        ] {
            assert_eq!(Admission::parse(&a.label()), Some(a));
        }
        for bad in ["", "random-", "random-101", "random-x", "lru"] {
            assert_eq!(Admission::parse(bad), None, "{bad}");
        }
        let labels: HashSet<_> = Offer::ALL.iter().map(|o| o.as_str()).collect();
        assert_eq!(labels.len(), Offer::ALL.len());
    }
}
