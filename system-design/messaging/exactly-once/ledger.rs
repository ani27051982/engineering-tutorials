//! The payment ledger: one shard per input partition, each a small
//! database with account balances, an **inbox** table of message ids
//! already applied, and (optionally) the input offset stored with the
//! output. A [`LocalTxn`] stages balance changes, inbox rows and the
//! offset and [`Shard::commit`] applies all of them or none, which is what
//! "the inbox row is written in the same local transaction as the side
//! effect" means. The message id is the inbox table's unique key: when two
//! consumers (an old owner that paused and the new one) both looked the id
//! up before either wrote it, the second commit fails as a whole.
//!
//! Two ways to make a redelivered message harmless:
//!
//! * **Inbox (message id).** Before applying, look the id up; apply and
//!   insert the id in one transaction. Catches every duplicate with the same
//!   id, wherever it came from (a producer retry written twice, a
//!   reprocessed input, a consumer crash), as long as the id is still in the
//!   inbox. Memory: one row per message in the dedupe window.
//! * **Offset stored with the output.** Store "next input offset" in the
//!   same transaction and restart from it instead of the broker's committed
//!   offset (what Flink sinks and Kafka Connect's exactly-once sinks do).
//!   One number per partition, but it only removes duplicates of the *same
//!   offset*: a duplicate record at a different offset (a producer retry
//!   written twice) is applied twice.
//!
//! The inbox may be bounded ([`Inbox::bounded`]): it forgets the oldest ids
//! first, and a duplicate that arrives after its id was forgotten is applied
//! again (the late duplicate of worked example 4). The service does not
//! bound it by count: it drops a row by its age ([`Inbox::forget`]).
//!
//! Author: Animesh Kumar Dubey

use std::collections::{BTreeMap, VecDeque};

/// Bytes one inbox row costs, for capacity estimates: a 24-byte id, an
/// 8-byte offset, and about 32 bytes of index and row overhead.
pub const INBOX_ENTRY_BYTES: u64 = 64;

/// A payment: the message the pipeline carries.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Payment {
    /// The message id, assigned by the client and kept end to end.
    pub id: String,
    /// The account to credit.
    pub account: String,
    /// Amount in cents.
    pub amount: i64,
}

impl Payment {
    /// The record value: `account:amount`.
    pub fn value(&self) -> String {
        format!("{}:{}", self.account, self.amount)
    }

    /// Parse a record (key = id, value = `account:amount`).
    pub fn parse(key: &str, value: &str) -> Option<Payment> {
        // From the right: an account may contain a colon, an amount cannot.
        let (account, amount) = value.rsplit_once(':')?;
        Some(Payment {
            id: key.to_string(),
            account: account.to_string(),
            amount: amount.parse().ok()?,
        })
    }
}

/// The set of message ids already applied, optionally bounded.
#[derive(Debug, Clone, Default)]
pub struct Inbox {
    ids: BTreeMap<String, u64>,
    order: VecDeque<String>,
    cap: Option<usize>,
    evicted: u64,
    peak: usize,
}

impl Inbox {
    /// Keeps every id (until pruned by the caller).
    pub fn unbounded() -> Self {
        Inbox::default()
    }

    /// Keeps the newest `cap` ids.
    pub fn bounded(cap: usize) -> Self {
        Inbox {
            cap: Some(cap),
            ..Inbox::default()
        }
    }

    /// The bound, if any.
    pub fn cap(&self) -> Option<usize> {
        self.cap
    }

    /// Whether `id` is remembered.
    pub fn contains(&self, id: &str) -> bool {
        self.ids.contains_key(id)
    }

    /// The input offset recorded with `id`.
    pub fn offset_of(&self, id: &str) -> Option<u64> {
        self.ids.get(id).copied()
    }

    fn insert(&mut self, id: String, offset: u64) {
        if self.ids.insert(id.clone(), offset).is_none() {
            self.order.push_back(id);
        }
        if let Some(cap) = self.cap {
            while self.order.len() > cap {
                let old = self.order.pop_front().expect("non-empty");
                self.ids.remove(&old);
                self.evicted += 1;
            }
        }
        self.peak = self.peak.max(self.ids.len());
    }

    /// Drop one id (its age says that no copy of it can come any more).
    /// Cheap for the oldest id, which is the one that goes first.
    pub fn forget(&mut self, id: &str) {
        if self.ids.remove(id).is_some() {
            if let Some(i) = self.order.iter().position(|o| o == id) {
                self.order.remove(i);
            }
        }
    }

    /// Ids remembered now.
    pub fn len(&self) -> usize {
        self.ids.len()
    }

    /// True when empty.
    pub fn is_empty(&self) -> bool {
        self.ids.is_empty()
    }

    /// Ids forgotten because of the bound.
    pub fn evicted(&self) -> u64 {
        self.evicted
    }

    /// Most ids held at once.
    pub fn peak(&self) -> usize {
        self.peak
    }

    /// Estimated memory, bytes.
    pub fn bytes(&self) -> u64 {
        self.ids.len() as u64 * INBOX_ENTRY_BYTES
    }
}

/// Writes staged by one local transaction.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct LocalTxn {
    deltas: Vec<(String, i64)>,
    inbox: Vec<(String, u64)>,
    next_offset: Option<u64>,
    entries: u64,
}

impl LocalTxn {
    /// Credit an account (one ledger entry).
    pub fn credit(&mut self, account: &str, amount: i64) {
        self.deltas.push((account.to_string(), amount));
        self.entries += 1;
    }

    /// Insert an inbox row.
    pub fn remember(&mut self, id: &str, offset: u64) {
        self.inbox.push((id.to_string(), offset));
    }

    /// Store the next input offset with the output.
    pub fn store_offset(&mut self, next: u64) {
        self.next_offset = Some(next);
    }

    /// Rows this transaction will write.
    pub fn rows(&self) -> u64 {
        self.deltas.len() as u64 + self.inbox.len() as u64 + u64::from(self.next_offset.is_some())
    }
}

/// One shard of the ledger: the state for one input partition.
#[derive(Debug, Clone)]
pub struct Shard {
    /// The input partition this shard belongs to.
    pub partition: u32,
    balances: BTreeMap<String, i64>,
    /// Ledger entries written.
    pub entries: u64,
    /// The inbox table.
    pub inbox: Inbox,
    /// Next input offset, stored with the output (`None` until first stored).
    pub stored_offset: Option<u64>,
    /// Local transactions committed.
    pub commits: u64,
    /// Rows written (ledger entries, inbox rows, offsets).
    pub rows_written: u64,
}

impl Shard {
    /// An empty shard with this inbox.
    pub fn new(partition: u32, inbox: Inbox) -> Self {
        Shard {
            partition,
            balances: BTreeMap::new(),
            entries: 0,
            inbox,
            stored_offset: None,
            commits: 0,
            rows_written: 0,
        }
    }

    /// Start a local transaction.
    pub fn begin(&self) -> LocalTxn {
        LocalTxn::default()
    }

    /// Apply every staged write at once, or none: returns false, with
    /// nothing written, when an inbox id is already in the table (its unique
    /// key) or the stored offset is already past the staged one. Then
    /// another consumer has applied the message since this one looked.
    pub fn commit(&mut self, t: LocalTxn) -> bool {
        let taken = t.inbox.iter().any(|(id, _)| self.inbox.contains(id))
            || matches!((t.next_offset, self.stored_offset), (Some(n), Some(s)) if n <= s);
        if taken {
            return false;
        }
        self.rows_written += t.rows();
        for (acct, amount) in t.deltas {
            *self.balances.entry(acct).or_insert(0) += amount;
        }
        self.entries += t.entries;
        for (id, off) in t.inbox {
            self.inbox.insert(id, off);
        }
        if let Some(o) = t.next_offset {
            self.stored_offset = Some(o);
        }
        self.commits += 1;
        true
    }

    /// An account's balance in cents.
    pub fn balance(&self, account: &str) -> i64 {
        *self.balances.get(account).unwrap_or(&0)
    }

    /// Every balance.
    pub fn balances(&self) -> &BTreeMap<String, i64> {
        &self.balances
    }

    /// Sum of all balances.
    pub fn total(&self) -> i64 {
        self.balances.values().sum()
    }
}

/// How a sink protects the ledger from redelivered messages.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Dedupe {
    /// Apply whatever arrives.
    None,
    /// Inbox lookup and inbox row in the same local transaction.
    Inbox,
    /// Next input offset stored in the same local transaction.
    OffsetWithOutput,
}

impl Dedupe {
    /// The name.
    pub fn as_str(&self) -> &'static str {
        match self {
            Dedupe::None => "none",
            Dedupe::Inbox => "inbox",
            Dedupe::OffsetWithOutput => "offset_with_output",
        }
    }
}

/// Apply one payment read at `offset` to the shard, as one local
/// transaction. Returns true when it was applied, false when the dedupe
/// mode recognised it as already applied.
pub fn apply(shard: &mut Shard, offset: u64, p: &Payment, dedupe: Dedupe) -> bool {
    match dedupe {
        Dedupe::Inbox if shard.inbox.contains(&p.id) => return false,
        Dedupe::OffsetWithOutput if shard.stored_offset.is_some_and(|o| offset < o) => {
            return false
        }
        _ => {}
    }
    let mut t = shard.begin();
    t.credit(&p.account, p.amount);
    match dedupe {
        Dedupe::Inbox => t.remember(&p.id, offset),
        Dedupe::OffsetWithOutput => t.store_offset(offset + 1),
        Dedupe::None => {}
    }
    shard.commit(t)
}

/// The ledger: shards by input partition.
#[derive(Debug, Clone)]
pub struct LedgerDb {
    /// The shards.
    pub shards: BTreeMap<u32, Shard>,
}

impl LedgerDb {
    /// `partitions` shards, each with an inbox made by `inbox`.
    pub fn new(partitions: u32, inbox: impl Fn() -> Inbox) -> Self {
        LedgerDb {
            shards: (0..partitions)
                .map(|p| (p, Shard::new(p, inbox())))
                .collect(),
        }
    }

    /// One shard.
    pub fn shard(&mut self, p: u32) -> &mut Shard {
        self.shards.get_mut(&p).expect("shard")
    }

    /// Sum of all balances.
    pub fn total(&self) -> i64 {
        self.shards.values().map(Shard::total).sum()
    }

    /// Ledger entries in all shards.
    pub fn entries(&self) -> u64 {
        self.shards.values().map(|s| s.entries).sum()
    }

    /// Inbox rows in all shards.
    pub fn inbox_rows(&self) -> usize {
        self.shards.values().map(|s| s.inbox.len()).sum()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pay(id: &str, amount: i64) -> Payment {
        Payment {
            id: id.into(),
            account: "acct-1".into(),
            amount,
        }
    }

    #[test]
    fn payment_round_trip() {
        let p = pay("p-1", 250);
        assert_eq!(Payment::parse("p-1", &p.value()), Some(p));
        assert_eq!(Payment::parse("x", "no-colon"), None);
        assert_eq!(Payment::parse("x", "a:notanumber"), None);
        let p = Payment {
            account: "bank:acct-1".into(),
            ..pay("p-2", 250)
        };
        assert_eq!(Payment::parse("p-2", &p.value()), Some(p));
    }

    #[test]
    fn a_local_transaction_is_all_or_nothing() {
        let mut s = Shard::new(0, Inbox::unbounded());
        let mut t = s.begin();
        t.credit("a", 5);
        t.remember("p-1", 0);
        t.store_offset(1);
        assert_eq!(t.rows(), 3);
        // Dropping an uncommitted transaction changes nothing (a crash).
        drop(t.clone());
        assert_eq!((s.balance("a"), s.inbox.len()), (0, 0));
        s.commit(t);
        assert_eq!(
            (s.balance("a"), s.inbox.len(), s.stored_offset),
            (5, 1, Some(1))
        );
        assert_eq!((s.entries, s.commits, s.rows_written), (1, 1, 3));
    }

    #[test]
    fn two_consumers_that_both_looked_first_write_once() {
        let mut s = Shard::new(0, Inbox::unbounded());
        // Both found p-1 missing and staged it; then both commit.
        let staged = |s: &Shard| {
            let mut t = s.begin();
            t.credit("a", 5);
            t.remember("p-1", 0);
            t
        };
        let (old_owner, new_owner) = (staged(&s), staged(&s));
        assert!(s.commit(new_owner));
        assert!(!s.commit(old_owner), "the id is the table's unique key");
        assert_eq!((s.balance("a"), s.entries, s.commits), (5, 1, 1));
        // The same with a stored offset.
        let mut s = Shard::new(0, Inbox::unbounded());
        let staged = |s: &Shard| {
            let mut t = s.begin();
            t.credit("a", 5);
            t.store_offset(1);
            t
        };
        let (old_owner, new_owner) = (staged(&s), staged(&s));
        assert!(s.commit(new_owner) && !s.commit(old_owner));
        assert_eq!((s.balance("a"), s.stored_offset), (5, Some(1)));
    }

    #[test]
    fn dedupe_modes() {
        let mut s = Shard::new(0, Inbox::unbounded());
        assert!(apply(&mut s, 0, &pay("p-1", 10), Dedupe::Inbox));
        assert!(
            !apply(&mut s, 0, &pay("p-1", 10), Dedupe::Inbox),
            "redelivery"
        );
        assert!(
            !apply(&mut s, 7, &pay("p-1", 10), Dedupe::Inbox),
            "same id, new offset"
        );
        assert_eq!(s.balance("acct-1"), 10);

        let mut s = Shard::new(0, Inbox::unbounded());
        assert!(apply(&mut s, 0, &pay("p-1", 10), Dedupe::OffsetWithOutput));
        assert!(!apply(&mut s, 0, &pay("p-1", 10), Dedupe::OffsetWithOutput));
        assert!(
            apply(&mut s, 1, &pay("p-1", 10), Dedupe::OffsetWithOutput),
            "a copy at another offset is not recognised"
        );
        assert_eq!(s.balance("acct-1"), 20);

        let mut s = Shard::new(0, Inbox::unbounded());
        assert!(apply(&mut s, 0, &pay("p-1", 10), Dedupe::None));
        assert!(apply(&mut s, 0, &pay("p-1", 10), Dedupe::None));
        assert_eq!(s.balance("acct-1"), 20);
        assert_eq!(Dedupe::OffsetWithOutput.as_str(), "offset_with_output");
    }

    #[test]
    fn a_bounded_inbox_forgets_the_oldest() {
        let mut s = Shard::new(0, Inbox::bounded(2));
        for (i, id) in ["a", "b", "c"].iter().enumerate() {
            assert!(apply(&mut s, i as u64, &pay(id, 1), Dedupe::Inbox));
        }
        assert_eq!(
            (s.inbox.len(), s.inbox.evicted(), s.inbox.peak()),
            (2, 1, 2)
        );
        assert!(
            apply(&mut s, 9, &pay("a", 1), Dedupe::Inbox),
            "late duplicate slips through"
        );
        assert!(!apply(&mut s, 9, &pay("c", 1), Dedupe::Inbox));
        assert_eq!(s.inbox.bytes(), 2 * INBOX_ENTRY_BYTES);
        assert_eq!(s.inbox.offset_of("c"), Some(2));
        s.inbox.forget("c");
        s.inbox.forget("never seen");
        assert_eq!((s.inbox.contains("c"), s.inbox.len()), (false, 1));
        let db = LedgerDb::new(3, Inbox::unbounded);
        assert_eq!(
            (db.shards.len(), db.total(), db.entries(), db.inbox_rows()),
            (3, 0, 0, 0)
        );
    }
}
