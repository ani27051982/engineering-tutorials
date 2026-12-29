//! Cross-partition operations, and why they hurt.
//!
//! A request that touches one partition is one round trip to one leader,
//! atomic by the leader's local transaction. A request that touches several
//! partitions needs, for atomicity, a two-phase commit (prepare on every
//! participant, then commit): twice the round trips, four messages per
//! participant, locks held across the network, and it fails if any one
//! participant is unavailable. A range scan over hash partitions has to ask
//! all of them.
//!
//! The fix is a partition key chosen so that what is read and written
//! together lives together: a hash tag such as `{user:42}:cart` and
//! `{user:42}:orders` (Redis Cluster hashes only the part in braces;
//! DynamoDB and Cassandra have an explicit partition key) puts a user's keys
//! in one partition.
//!
//! [`torn_transfer`] shows the failure a multi-partition write without an
//! atomic commit allows, on the real [`Cluster`]: the first half of a
//! transfer is applied, the second half hits a partition frozen for a move,
//! and a reader sees money missing.
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::{partition_of, Advance, Cluster, ClusterConfig, Op, Reply};
use crate::rng::SplitMix64;
use std::collections::BTreeSet;

/// The partition of a key, honouring a `{hash tag}`: if the key contains
/// `{...}` with something inside, only that part is hashed.
pub fn tagged_partition(key: &str, partitions: u32) -> u32 {
    if let Some(open) = key.find('{') {
        if let Some(len) = key[open + 1..].find('}') {
            if len > 0 {
                return partition_of(&key[open + 1..open + 1 + len], partitions);
            }
        }
    }
    partition_of(key, partitions)
}

/// What a batch of multi-key transactions cost.
#[derive(Debug, Clone, PartialEq)]
pub struct TxnCost {
    /// Keys per transaction.
    pub keys: usize,
    /// Percent that touched one partition.
    pub single_partition_pct: f64,
    /// Mean partitions touched.
    pub mean_partitions: f64,
    /// Mean messages: 2 for a single partition, 4 per participant for 2PC.
    pub mean_messages: f64,
    /// Mean round trips on the critical path: 1, or 2 for 2PC.
    pub mean_round_trips: f64,
    /// Percent of transactions that fail when each partition is
    /// unavailable 0.1% of the time (any participant down fails it).
    pub fail_pct_at_99_9: f64,
}

/// `n` transactions, each over `k` keys of one user (`user:<u>:<field>`),
/// with or without a hash tag, over `partitions` partitions.
pub fn txn_costs(n: usize, k: usize, partitions: u32, tagged: bool, seed: u64) -> TxnCost {
    let mut rng = SplitMix64::new(seed);
    let fields = [
        "profile", "cart", "orders", "points", "settings", "inbox", "wishlist", "reviews",
    ];
    assert!(k <= fields.len(), "a transaction's keys must be different");
    let (mut single, mut parts_sum, mut msgs, mut rts, mut fail) =
        (0usize, 0usize, 0usize, 0usize, 0.0f64);
    for _ in 0..n {
        let u = rng.below(1_000_000);
        let parts: BTreeSet<u32> = (0..k)
            .map(|i| {
                let key = if tagged {
                    format!("{{user:{u}}}:{}", fields[i])
                } else {
                    format!("user:{u}:{}", fields[i])
                };
                tagged_partition(&key, partitions)
            })
            .collect();
        let m = parts.len();
        parts_sum += m;
        if m == 1 {
            single += 1;
            msgs += 2;
            rts += 1;
        } else {
            msgs += 4 * m;
            rts += 2;
        }
        let mut up = 1.0;
        for _ in 0..m {
            up *= 0.999;
        }
        fail += 1.0 - up;
    }
    let nf = n as f64;
    TxnCost {
        keys: k,
        single_partition_pct: 100.0 * single as f64 / nf,
        mean_partitions: parts_sum as f64 / nf,
        mean_messages: msgs as f64 / nf,
        mean_round_trips: rts as f64 / nf,
        fail_pct_at_99_9: 100.0 * fail / nf,
    }
}

/// Partitions a scan of `count` consecutive user ids touches: every
/// partition that holds one of them under hash partitioning.
pub fn hash_scan_partitions(first: usize, count: usize, partitions: u32) -> usize {
    (first..first + count)
        .map(|i| partition_of(&format!("user:{i:06}"), partitions))
        .collect::<BTreeSet<_>>()
        .len()
}

/// The torn transfer: move 10 from `acct:a` to `acct:b` (100 each) with
/// two independent writes, while `acct:b`'s partition is frozen for a move.
/// Returns (what a reader sees as the total after the first write, total
/// after the client's retry, the second write's first answer).
pub fn torn_transfer() -> (i64, i64, String) {
    let cfg = ClusterConfig {
        partitions: 16,
        ..ClusterConfig::default()
    };
    let mut c = Cluster::new(cfg, &[1, 2, 3, 4]).expect("cluster");
    // Two accounts in different partitions.
    let (a, b) = ("acct:a", "acct:b");
    assert_ne!(c.partition_of(a), c.partition_of(b));
    let write = |c: &mut Cluster, k: &str, v: i64| -> Reply {
        let p = c.partition_of(k);
        let r = c.table().routes[p as usize].clone();
        c.handle(
            r.leader().unwrap(),
            k,
            r.epoch,
            Op::Put {
                value: v.to_string(),
                size: 8,
            },
        )
    };
    let read = |c: &Cluster, k: &str| -> i64 {
        c.read_authoritative(k)
            .map_or(0, |e| e.value.parse().unwrap())
    };
    write(&mut c, a, 100);
    write(&mut c, b, 100);
    // Start moving b's partition and run it to the freeze.
    let pb = c.partition_of(b);
    let route = c.table().routes[pb as usize].clone();
    let to = (1..=4)
        .find(|n| !route.replicas.contains(n))
        .expect("a free node");
    let id = c
        .start_migration(pb, route.leader(), to, "rebalance")
        .expect("start");
    while let Advance::Progress(_) = c.advance(id, 1 << 20) {}
    write(&mut c, a, 90);
    let second = write(&mut c, b, 110);
    let seen = read(&c, a) + read(&c, b);
    let first_answer = match &second {
        Reply::TryAgain { reason, .. } => format!("TRY_AGAIN ({reason})"),
        other => format!("{other:?}"),
    };
    c.flip(id).expect("flip");
    write(&mut c, b, 110);
    (seen, read(&c, a) + read(&c, b), first_answer)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn eight_keys_are_eight_different_keys() {
        // k random keys over P partitions touch P (1 - (1 - 1/P)^k) of them.
        for k in [2, 4, 8] {
            let expected = 64.0 * (1.0 - (63.0f64 / 64.0).powi(k));
            let got = txn_costs(10_000, k as usize, 64, false, 1).mean_partitions;
            assert!((got - expected).abs() < 0.05, "{k}: {got} vs {expected}");
        }
    }

    #[test]
    fn hash_tags_keep_a_users_keys_together() {
        assert_eq!(
            tagged_partition("{user:42}:cart", 64),
            tagged_partition("{user:42}:orders", 64)
        );
        assert_eq!(tagged_partition("{}x", 64), partition_of("{}x", 64));
        let tagged = txn_costs(2_000, 3, 64, true, 1);
        assert_eq!(tagged.single_partition_pct, 100.0);
        assert_eq!(tagged.mean_round_trips, 1.0);
        let plain = txn_costs(2_000, 3, 64, false, 1);
        assert!(plain.single_partition_pct < 1.0, "{plain:?}");
        assert!(plain.mean_messages > 11.0);
        assert!(plain.fail_pct_at_99_9 > 0.29);
    }

    #[test]
    fn a_hash_scan_touches_most_partitions() {
        assert!(hash_scan_partitions(1_000, 100, 64) > 40);
    }

    #[test]
    fn a_transfer_without_atomic_commit_is_seen_torn() {
        let (seen, after, answer) = torn_transfer();
        assert_eq!(seen, 190);
        assert_eq!(after, 200);
        assert!(answer.starts_with("TRY_AGAIN"), "{answer}");
    }
}
