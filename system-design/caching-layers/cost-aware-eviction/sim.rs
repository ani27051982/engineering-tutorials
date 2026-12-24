//! Replay a trace through a cache on a virtual clock and measure what it
//! was worth.
//!
//! A **hit ratio** counts every hit the same. The report adds the numbers a
//! database owner asks for: bytes served, database time saved, bytes written
//! to flash and exclusive locks per hit.
//!
//! Author: Animesh Kumar Dubey

use crate::flash::{Admission, FlashConfig, Offer, DAY_US};
use crate::policy::{EvictionPolicy, Item, PolicyKind};
use crate::rng::{pct, round_to};
use crate::tier::{Lookup, TierStats, TieredCache};
use crate::trace::Workload;

/// Virtual time between two reads: one second. Caches and traffic are a small
/// slice of production, scaled down together: with 10,000 times the bytes and
/// 10,000 reads per second, the flash writes per day *relative to the size of
/// the flash* stay the same.
pub const READ_INTERVAL_US: u64 = 1_000_000;

/// Where a read was answered.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Source {
    /// The memory cache.
    Memory,
    /// The flash tier.
    Flash,
    /// The database.
    Database,
}

/// A cache under simulation, with its virtual clock and totals.
pub struct Sim {
    cache: TieredCache<()>,
    now_us: u64,
    reads: u64,
    bytes: u64,
    bytes_hit: u64,
    cost_us: u64,
    cost_spent_us: u64,
}

impl Sim {
    /// A simulation of this policy, and flash if configured.
    pub fn new(policy: Box<dyn EvictionPolicy>, flash: Option<FlashConfig>) -> Self {
        Sim {
            cache: TieredCache::new(policy, flash),
            now_us: 0,
            reads: 0,
            bytes: 0,
            bytes_hit: 0,
            cost_us: 0,
            cost_spent_us: 0,
        }
    }

    /// The cache.
    pub fn cache(&self) -> &TieredCache<()> {
        &self.cache
    }

    /// The cache, to fail or recover its flash tier.
    pub fn cache_mut(&mut self) -> &mut TieredCache<()> {
        &mut self.cache
    }

    /// Read one item through memory, flash and the database.
    pub fn read(&mut self, item: Item) -> Source {
        self.now_us += READ_INTERVAL_US;
        self.reads += 1;
        self.bytes += item.size;
        self.cost_us += item.cost_us;
        let source = match self.cache.lookup(item.key) {
            Lookup::Hit { exclusive, .. } => {
                if exclusive {
                    self.cache.promote(item.key);
                }
                Source::Memory
            }
            Lookup::Miss => match self.cache.flash_get(item.key, self.now_us) {
                Some(()) => Source::Flash,
                None => {
                    self.cache.fill(item, (), self.now_us);
                    Source::Database
                }
            },
        };
        if source == Source::Database {
            self.cost_spent_us += item.cost_us;
        } else {
            self.bytes_hit += item.size;
        }
        source
    }

    /// Read a whole trace.
    pub fn run(&mut self, trace: &[Item]) -> &mut Self {
        for &item in trace {
            self.read(item);
        }
        self
    }

    /// Everything measured so far.
    pub fn report(&self) -> Report {
        let flash = self.cache.flash();
        Report {
            policy: self.cache.policy().name(),
            reads: self.reads,
            bytes: self.bytes,
            bytes_hit: self.bytes_hit,
            cost_us: self.cost_us,
            cost_spent_us: self.cost_spent_us,
            tier: self.cache.stats(),
            search_steps: self.cache.policy().search_steps(),
            flash_written: flash.map_or(0, |f| f.written_bytes()),
            flash_over_budget: flash.map_or(0, |f| f.offers(Offer::OverBudget)),
            flash_capacity: flash.map_or(0, |f| f.config().capacity),
            elapsed_us: self.now_us,
        }
    }
}

/// The totals of one run.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Report {
    /// The policy's name.
    pub policy: &'static str,
    /// Reads.
    pub reads: u64,
    /// Bytes asked for.
    pub bytes: u64,
    /// Bytes answered from memory or flash.
    pub bytes_hit: u64,
    /// Database time the reads would take without a cache.
    pub cost_us: u64,
    /// Database time they took.
    pub cost_spent_us: u64,
    /// Hits, locks and evictions.
    pub tier: TierStats,
    /// Queue steps spent looking for victims.
    pub search_steps: u64,
    /// Bytes written to flash.
    pub flash_written: u64,
    /// Items the write budget refused.
    pub flash_over_budget: u64,
    /// Size of the flash tier.
    pub flash_capacity: u64,
    /// Virtual time covered.
    pub elapsed_us: u64,
}

impl Report {
    /// Reads answered without the database.
    pub fn hits(&self) -> u64 {
        self.tier.memory_hits + self.tier.flash_hits
    }

    /// Object hit ratio, percent.
    pub fn hit_pct(&self) -> f64 {
        pct(self.hits(), self.reads)
    }

    /// Byte hit ratio, percent.
    pub fn byte_hit_pct(&self) -> f64 {
        pct(self.bytes_hit, self.bytes)
    }

    /// Database time saved, percent of what no cache would cost.
    pub fn db_saved_pct(&self) -> f64 {
        pct(self.cost_us - self.cost_spent_us, self.cost_us)
    }

    /// Exclusive locks per 100 memory hits.
    pub fn locks_per_100_hits(&self) -> f64 {
        pct(self.tier.exclusive_hits, self.tier.memory_hits)
    }

    /// Counter writes under the shared lock per 100 memory hits.
    pub fn counter_writes_per_100_hits(&self) -> f64 {
        pct(self.tier.counter_writes, self.tier.memory_hits)
    }

    /// Search steps per 100 evictions.
    pub fn steps_per_100_evictions(&self) -> f64 {
        pct(self.search_steps, self.tier.evictions)
    }

    /// How many times a day the whole flash tier is rewritten.
    pub fn drive_writes_per_day(&self) -> f64 {
        let full = self.flash_capacity.max(1) as f64;
        let days = self.elapsed_us.max(1) as f64 / DAY_US as f64;
        round_to(self.flash_written as f64 / full / days, 2)
    }
}

/// Run `kind` with `capacity` bytes over `trace`.
pub fn replay(
    kind: PolicyKind,
    capacity: u64,
    flash: Option<FlashConfig>,
    trace: &[Item],
) -> Report {
    let mean = trace.iter().map(|i| i.size).sum::<u64>() / (trace.len() as u64).max(1);
    let expected = (capacity / mean.max(1)) as usize;
    let mut sim = Sim::new(kind.build(capacity, expected), flash);
    sim.run(trace).report()
}

/// Reads per trace of the comparison.
pub const TRACE_READS: usize = 200_000;
/// The seed of every trace of the comparison.
pub const SEED: u64 = 42;
/// Memory sizes of the comparison, in percent of the catalogue's bytes.
pub const MEMORY_SHARES: [u64; 2] = [1, 10];
/// Flash size of the comparison, as a multiple of the memory.
pub const FLASH_TIMES_MEMORY: u64 = 4;

/// One cell of the comparison: a policy on a workload at one memory size.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Cell {
    /// The workload.
    pub workload: Workload,
    /// Memory in percent of the catalogue's bytes.
    pub memory_share: u64,
    /// Memory alone.
    pub memory: Report,
    /// The same with a flash tier that takes everything that leaves memory.
    pub with_flash: Report,
}

/// Every policy on every workload at every size, on the same reads.
pub fn compare() -> Vec<Cell> {
    Workload::ALL.into_iter().flat_map(compare_on).collect()
}

fn compare_on(workload: Workload) -> Vec<Cell> {
    let trace = workload.trace(TRACE_READS, SEED);
    let mut cells = Vec::new();
    for memory_share in MEMORY_SHARES {
        let capacity = workload.catalogue_bytes() * memory_share / 100;
        let flash = FlashConfig {
            capacity: capacity * FLASH_TIMES_MEMORY,
            admission: Admission::All,
            budget_per_day: None,
            remember: 0,
        };
        for kind in PolicyKind::ALL {
            cells.push(Cell {
                workload,
                memory_share,
                memory: replay(kind, capacity, None, &trace),
                with_flash: replay(kind, capacity, Some(flash), &trace),
            });
        }
    }
    cells
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_report_weighs_hits_by_bytes_and_by_cost() {
        let (cheap, dear) = (Item::new(1, 100, 1_000), Item::new(2, 300, 9_000));
        let mut sim = Sim::new(PolicyKind::Lru.build(1_000, 10), None);
        assert_eq!(sim.read(cheap), Source::Database);
        assert_eq!(sim.read(dear), Source::Database);
        assert_eq!(sim.read(dear), Source::Memory);
        let r = sim.run(&[dear]).report();
        assert_eq!((r.reads, r.hits()), (4, 2));
        assert_eq!(r.hit_pct(), 50.0);
        assert_eq!(r.byte_hit_pct(), 60.0); // 600 of 1,000 bytes
        assert_eq!(r.db_saved_pct(), 64.29); // 18 of 28 ms
        assert_eq!((r.locks_per_100_hits(), r.flash_written), (100.0, 0));
        assert_eq!(r.drive_writes_per_day(), 0.0);
    }

    #[test]
    fn flash_writes_are_reported_per_day_of_virtual_time() {
        let flash = FlashConfig {
            capacity: 1_000,
            admission: Admission::All,
            budget_per_day: None,
            remember: 0,
        };
        // 8,640 reads of new items at one per second: a tenth of a day.
        let trace: Vec<Item> = (0..8_640).map(|k| Item::new(k, 10, 1)).collect();
        let r = replay(PolicyKind::Lru, 100, Some(flash), &trace);
        assert_eq!(r.flash_written, 86_300, "all but the ten still in memory");
        assert_eq!(r.drive_writes_per_day(), 863.0);
        assert_eq!(r.steps_per_100_evictions(), 0.0);
        assert_eq!(r.counter_writes_per_100_hits(), 0.0);
    }

    #[test]
    fn an_item_found_in_flash_costs_no_database_time() {
        let flash = FlashConfig {
            capacity: 100,
            admission: Admission::All,
            budget_per_day: None,
            remember: 0,
        };
        let mut sim = Sim::new(PolicyKind::Lru.build(1, 1), Some(flash));
        let (a, b) = (Item::new(1, 1, 5), Item::new(2, 1, 5));
        sim.run(&[a, b]);
        assert_eq!(sim.read(a), Source::Flash);
        assert_eq!(sim.report().cost_spent_us, 10);
        sim.cache_mut().flash_mut().unwrap().fail();
        assert_eq!(sim.read(b), Source::Database);
        assert!(!sim.cache().flash().unwrap().is_up());
    }
}
