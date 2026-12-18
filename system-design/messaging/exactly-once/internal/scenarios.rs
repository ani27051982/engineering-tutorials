//! The deterministic scripts behind the regression golden files (the
//! lesson's worked examples).
//!
//! `cmd/golden` (`make golden`) writes their output to
//! `tests/regression/golden/`, `cmd/scenarios` prints it, and the regression
//! suite runs them again and compares. All three include this one file
//! (`#[path = ...] mod scenarios;`), so they can never drift apart.
//!
//! Author: Animesh Kumar Dubey

use exactly_once::broker::{
    AppendError, Appended, Batch, Broker, Isolation, Partition, ProducerMeta,
};
use exactly_once::external::{ApiResult, ExternalApi, DAY_MS};
use exactly_once::group::ConsumerGroup;
use exactly_once::impossibility::{check, executions, Strategy as SendStrategy};
use exactly_once::ledger::{apply, Dedupe, Inbox, Payment, Shard, INBOX_ENTRY_BYTES};
use exactly_once::pipeline::{Outcome, Pipeline};
use exactly_once::producer::{describe, Producer, SendError};
use exactly_once::rng::round_to;
use exactly_once::sim::{
    inbox_bytes, partition_sweep, run_standard, simulate, standard_strategies, standard_workload,
    txn_interval_sweep, window_sweep, Report,
};
use exactly_once::txn::Coordinator;
use serde_json::{json, Value};

/// Every golden file: (name without .json, content).
pub fn all() -> Vec<(&'static str, Value)> {
    vec![
        ("impossibility", impossibility()),
        ("idempotent_producer", idempotent_producer()),
        ("transactions", transactions()),
        ("inbox", inbox()),
        ("side_effects", side_effects()),
        ("rebalance", rebalance()),
        ("loadtest", loadtest()),
    ]
}

fn pay(id: &str, account: &str, amount: i64) -> Payment {
    Payment {
        id: id.into(),
        account: account.into(),
        amount,
    }
}

fn appended(r: &Result<Appended, AppendError>) -> String {
    match r {
        Ok(Appended::New(o)) => format!("written at offset {o}"),
        Ok(Appended::Duplicate(o)) => format!("duplicate of offset {o}, not written"),
        Err(AppendError::StaleSequence) => {
            "refused: sequence older than the 5 batches remembered (the producer cannot tell if it was written)".into()
        }
        Err(e) => describe(&SendError::Append(*e)),
    }
}

fn batch(key: &str, pid: u64, epoch: u16, seq: u64, txn: bool) -> Batch {
    Batch {
        records: vec![(key.into(), "acct-1:100".into())],
        producer: (pid != 0).then_some(ProducerMeta {
            pid,
            epoch,
            base_seq: seq,
        }),
        transactional: txn,
    }
}

fn keys(p: &Partition) -> Vec<String> {
    p.log()
        .iter()
        .map(|r| {
            if r.key.is_empty() {
                format!("{}:{}", r.offset, r.value)
            } else {
                format!("{}:{}", r.offset, r.key)
            }
        })
        .collect()
}

/// Example 1: exactly-once delivery is impossible. Every sender strategy
/// over `H` rounds against every network behaviour with up to `f` lost
/// copies or acks: none delivers exactly once; with dedupe at the receiver
/// the retrying ones process exactly once.
pub fn impossibility() -> Value {
    let table: Vec<Value> = [(1, 1), (2, 1), (3, 1), (3, 2), (4, 1), (4, 3), (3, 0)]
        .iter()
        .map(|&(h, f)| {
            let c = check(h, f);
            json!({"rounds": h, "max_failures": f, "strategies": c.strategies,
                   "executions": c.executions, "can_lose": c.can_lose,
                   "can_duplicate": c.can_duplicate,
                   "exactly_once_delivery": c.exactly_once_delivery,
                   "exactly_once_processing_with_dedupe": c.exactly_once_processing})
        })
        .collect();
    let witness = |s: SendStrategy, copies: &[&str]| {
        let ex = executions(s, 3, 3);
        let e = ex
            .iter()
            .find(|e| e.copies.iter().map(|n| n.as_str()).collect::<Vec<_>>() == copies)
            .expect("execution");
        json!({"network": copies, "sender_saw": e.observed, "deliveries": e.deliveries,
               "processed_with_dedupe": e.deliveries.min(1)})
    };
    json!({
        "exhaustive_check": table,
        "send_once": [
            witness(SendStrategy::send_once(), &["lost"]),
            witness(SendStrategy::send_once(), &["ack lost"]),
        ],
        "retry_until_ack": [
            witness(SendStrategy::retry_until_ack(3), &["lost", "delivered"]),
            witness(SendStrategy::retry_until_ack(3), &["ack lost", "delivered"]),
        ],
    })
}

/// Example 2: the idempotent producer. A lost ack and a retry with and
/// without producer ids, a sequence gap, the dedupe window, failover with
/// and without rebuilding the producer table, and a zombie fenced by epoch.
pub fn idempotent_producer() -> Value {
    // Without producer ids: the retry is a second record.
    let mut plain = Partition::new(true);
    let first = plain.append(&batch("p-1", 0, 0, 0, false));
    let retry = plain.append(&batch("p-1", 0, 0, 0, false));
    let plain_json = json!({"send": appended(&first), "retry_after_lost_ack": appended(&retry),
                            "log": keys(&plain)});

    // With pid 7, epoch 0.
    let mut p = Partition::new(true);
    let mut steps = Vec::new();
    let mut step = |p: &mut Partition, what: &str, b: Batch| {
        let r = p.append(&b);
        steps.push(
            json!({"step": what, "seq": b.producer.map(|m| m.base_seq), "result": appended(&r)}),
        );
    };
    step(&mut p, "send p-1", batch("p-1", 7, 0, 0, false));
    step(&mut p, "ack lost, retry p-1", batch("p-1", 7, 0, 0, false));
    step(&mut p, "send p-2", batch("p-2", 7, 0, 1, false));
    step(
        &mut p,
        "p-4 arrives before p-3 (p-3 still in flight)",
        batch("p-4", 7, 0, 3, false),
    );
    step(&mut p, "send p-3", batch("p-3", 7, 0, 2, false));
    step(&mut p, "retry p-4", batch("p-4", 7, 0, 3, false));
    for (i, k) in ["p-5", "p-6", "p-7", "p-8", "p-9"].iter().enumerate() {
        p.append(&batch(k, 7, 0, 4 + i as u64, false))
            .expect("in order");
    }
    step(
        &mut p,
        "very late retry of p-1 (older than the last 5 batches)",
        batch("p-1", 7, 0, 0, false),
    );
    let log = keys(&p);

    // Failover: the retried batch arrives at the new leader.
    let mut rebuilt = Partition::new(true);
    rebuilt
        .append(&batch("p-1", 7, 0, 0, false))
        .expect("first");
    let mut forgot = rebuilt.clone();
    rebuilt.fail_over(true);
    forgot.fail_over(false);
    let retry_rebuilt = rebuilt.append(&batch("p-1", 7, 0, 0, false));
    let retry_forgot = forgot.append(&batch("p-1", 7, 0, 0, false));

    // acks=1: the leader acked a record that was not replicated.
    let mut acks1 = Partition::new(false);
    acks1.append(&batch("p-1", 7, 0, 0, false)).expect("a");
    acks1.replicate_to(1);
    acks1.append(&batch("p-2", 7, 0, 1, false)).expect("b");
    let lost = acks1.fail_over(true);

    // Zombie: the old instance of a transactional producer after a pause.
    let mut broker = Broker::new();
    broker.create_topic("entries", 1, true);
    let mut coord = Coordinator::default();
    let mut old = Producer::transactional(&mut coord, &mut broker, "processor");
    let b1 = old.batch("entries", 0, vec![("p-1".into(), "acct-1:100".into())]);
    let r1 = old.send(&mut coord, &mut broker, "entries", 0, &b1, 0);
    // The old instance stalls (GC pause, network partition); its lease runs
    // out and a new instance starts with the same transactional id.
    let mut new = Producer::transactional(&mut coord, &mut broker, "processor");
    let b2 = new.batch("entries", 0, vec![("p-1".into(), "acct-1:100".into())]);
    let r2 = new.send(&mut coord, &mut broker, "entries", 0, &b2, 10);
    new.end(&mut coord, &mut broker, true).expect("commit");
    // The old one wakes up and carries on.
    let b3 = old.batch("entries", 0, vec![("p-2".into(), "acct-2:50".into())]);
    let r3 = old.send(&mut coord, &mut broker, "entries", 0, &b3, 20);
    let rc: Vec<String> = broker
        .fetch("entries", 0, 0, Isolation::ReadCommitted, 100)
        .records
        .iter()
        .map(|r| format!("{}:{}", r.offset, r.key))
        .collect();

    json!({
        "without_producer_id": plain_json,
        "with_producer_id": {"pid": 7, "epoch": 0, "steps": steps, "log": log},
        "failover": {
            "new_leader_rebuilds_producer_table": appended(&retry_rebuilt),
            "new_leader_forgets_sequences": appended(&retry_forgot),
        },
        "acks_1_failover": {"acked_records": 2, "replicated": 1, "lost_on_failover": lost},
        "zombie": {
            "old_instance_first_send": r1.map(|a| a.offset()).map_err(|e| describe(&e)).ok(),
            "new_instance_send": r2.map(|a| a.offset()).map_err(|e| describe(&e)).ok(),
            "old_instance_after_pause": match r3 {
                Ok(a) => format!("written at {}", a.offset()),
                Err(e) => describe(&e),
            },
            "old_instance_fenced": old.fenced,
            "coordinator_log": coord.log.clone(),
            "read_committed": rc,
        },
    })
}

/// Example 3: transactional read-process-write. The processor reads three
/// payments, writes ledger entries to two partitions and the input offset,
/// and commits all of it at once; then it crashes in the middle of a second
/// transaction, and the new instance aborts it.
pub fn transactions() -> Value {
    let mut broker = Broker::new();
    broker.create_topic("payments", 1, true);
    broker.create_topic("entries", 2, true);
    let mut coord = Coordinator::default();
    for (i, acct) in ["acct-1", "acct-2", "acct-3", "acct-4", "acct-5"]
        .iter()
        .enumerate()
    {
        let b = Batch {
            records: vec![(format!("p-{}", i + 1), format!("{acct}:{}", 100 * (i + 1)))],
            producer: None,
            transactional: false,
        };
        broker.append("payments", 0, &b).expect("input");
    }
    let view = |broker: &Broker, iso: Isolation| -> Vec<Vec<String>> {
        (0..2)
            .map(|p| {
                broker
                    .fetch("entries", p, 0, iso, 100)
                    .records
                    .iter()
                    .map(|r| format!("{}:{}", r.offset, r.key))
                    .collect()
            })
            .collect()
    };
    let mut proc1 = Producer::transactional(&mut coord, &mut broker, "processor");
    // Transaction 1: p-1..p-3.
    let input = broker.fetch("payments", 0, 0, Isolation::ReadCommitted, 3);
    for r in &input.records {
        let part = exactly_once::broker::partition_for(&r.key, 2);
        let b = proc1.batch("entries", part, vec![(r.key.clone(), r.value.clone())]);
        proc1
            .send(&mut coord, &mut broker, "entries", part, &b, 1)
            .expect("send");
    }
    proc1
        .send_offsets(
            &mut coord,
            &mut broker,
            "processor",
            &[("payments", 0, input.next_offset)],
            1,
        )
        .expect("offsets");
    let open_lso: Vec<(u64, u64)> = (0..2)
        .map(|p| {
            let part = broker.partition("entries", p);
            (part.high_watermark(), part.last_stable_offset())
        })
        .collect();
    let during = json!({
        "read_uncommitted": view(&broker, Isolation::ReadUncommitted),
        "read_committed": view(&broker, Isolation::ReadCommitted),
        "high_watermark_and_lso": open_lso,
        "committed_input_offset": broker.offsets.committed("processor", "payments", 0),
    });
    let markers = proc1.end(&mut coord, &mut broker, true).expect("commit");
    let after_commit = json!({
        "markers_written": markers,
        "read_committed": view(&broker, Isolation::ReadCommitted),
        "committed_input_offset": broker.offsets.committed("processor", "payments", 0),
    });
    // Transaction 2: p-4, p-5 written, then the processor crashes.
    let input = broker.fetch("payments", 0, 3, Isolation::ReadCommitted, 2);
    for r in &input.records {
        let part = exactly_once::broker::partition_for(&r.key, 2);
        let b = proc1.batch("entries", part, vec![(r.key.clone(), r.value.clone())]);
        proc1
            .send(&mut coord, &mut broker, "entries", part, &b, 2)
            .expect("send");
    }
    let mut proc2 = Producer::transactional(&mut coord, &mut broker, "processor");
    let restart_from = broker.offsets.committed("processor", "payments", 0);
    let after_crash = json!({
        "read_uncommitted": view(&broker, Isolation::ReadUncommitted),
        "read_committed": view(&broker, Isolation::ReadCommitted),
        "new_instance_restarts_input_at": restart_from,
        "aborted_ranges": (0..2).map(|p| broker.partition("entries", p).aborted().len()).collect::<Vec<_>>(),
    });
    // The new instance redoes p-4, p-5.
    let input = broker.fetch("payments", 0, restart_from, Isolation::ReadCommitted, 10);
    for r in &input.records {
        let part = exactly_once::broker::partition_for(&r.key, 2);
        let b = proc2.batch("entries", part, vec![(r.key.clone(), r.value.clone())]);
        proc2
            .send(&mut coord, &mut broker, "entries", part, &b, 3)
            .expect("send");
    }
    proc2
        .send_offsets(
            &mut coord,
            &mut broker,
            "processor",
            &[("payments", 0, input.next_offset)],
            3,
        )
        .expect("offsets");
    // The coordinator crashes after PrepareCommit and before the markers.
    coord
        .prepare("processor", proc2.pid, proc2.epoch, true)
        .expect("prepare");
    let before_recovery = view(&broker, Isolation::ReadCommitted);
    let recovered = coord.recover(&mut broker);
    let entries_total: usize = view(&broker, Isolation::ReadCommitted)
        .iter()
        .map(Vec::len)
        .sum();
    json!({
        "input": ["p-1 acct-1 100", "p-2 acct-2 200", "p-3 acct-3 300", "p-4 acct-4 400", "p-5 acct-5 500"],
        "txn_1_open": during,
        "txn_1_committed": after_commit,
        "txn_2_processor_crashed": after_crash,
        "txn_3_coordinator_crashed_after_prepare": {
            "read_committed_before_recovery": before_recovery,
            "transactions_finished_by_recovery": recovered,
            "read_committed_after_recovery": view(&broker, Isolation::ReadCommitted),
            "committed_input_offset": broker.offsets.committed("processor", "payments", 0),
        },
        "entries_visible_to_read_committed": entries_total,
        "full_log_with_markers": (0..2).map(|p| keys(broker.partition("entries", p))).collect::<Vec<_>>(),
        "coordinator_log": coord.log.clone(),
    })
}

/// Example 4: the consumer-side inbox. The sink applies p-1..p-3, commits
/// the ledger, and crashes before the offset commit; the restarted sink
/// gets all three again. Then a bounded inbox forgets p-1 and a late
/// duplicate gets through.
pub fn inbox() -> Value {
    let input = [
        pay("p-1", "acct-1", 100),
        pay("p-2", "acct-2", 200),
        pay("p-3", "acct-1", 300),
    ];
    let run = |dedupe: Dedupe| {
        let mut shard = Shard::new(0, Inbox::unbounded());
        let mut applied = Vec::new();
        // First life: apply 0..3, crash before committing offset 3.
        for (off, p) in input.iter().enumerate() {
            applied.push(apply(&mut shard, off as u64, p, dedupe));
        }
        // Restart from committed offset 0: everything again.
        for (off, p) in input.iter().enumerate() {
            applied.push(apply(&mut shard, off as u64, p, dedupe));
        }
        json!({"dedupe": dedupe.as_str(), "applied": applied,
               "acct_1_cents": shard.balance("acct-1"), "ledger_total_cents": shard.total(),
               "expected_total_cents": 600, "rows_written": shard.rows_written,
               "inbox_rows": shard.inbox.len()})
    };
    // The bug: the inbox row written in a second transaction after the ledger.
    let mut split = Shard::new(0, Inbox::unbounded());
    let mut t = split.begin();
    t.credit("acct-1", 100);
    split.commit(t); // ledger entry committed
                     // crash here: the inbox row for p-1 is never written
    let redelivered = apply(&mut split, 0, &input[0], Dedupe::Inbox);

    // Bounded inbox, 3 rows.
    let mut bounded = Shard::new(0, Inbox::bounded(3));
    let mut trace = Vec::new();
    for (i, id) in ["p-1", "p-2", "p-3", "p-4", "p-5"].iter().enumerate() {
        apply(
            &mut bounded,
            i as u64,
            &pay(id, "acct-1", 100),
            Dedupe::Inbox,
        );
    }
    for (id, off) in [("p-4", 3), ("p-1", 0)] {
        let applied = apply(&mut bounded, off, &pay(id, "acct-1", 100), Dedupe::Inbox);
        trace.push(json!({"late_duplicate": id, "applied_again": applied}));
    }
    json!({
        "crash_between_ledger_commit_and_offset_commit": [
            run(Dedupe::None), run(Dedupe::Inbox), run(Dedupe::OffsetWithOutput)
        ],
        "inbox_in_separate_transaction": {
            "crash_after_ledger_before_inbox_row": true,
            "redelivered_p1_applied_again": redelivered,
            "acct_1_cents": split.balance("acct-1"),
        },
        "bounded_inbox_3_rows": {
            "kept": ["p-3", "p-4", "p-5"],
            "evicted": bounded.inbox.evicted(),
            "late_duplicates": trace,
            "acct_1_cents": bounded.balance("acct-1"),
            "expected_cents": 500,
        },
        "inbox_row_bytes": INBOX_ENTRY_BYTES,
    })
}

/// Example 5: external side effects. A card charge whose response is lost
/// is retried without a key, with a key, with the key reused for a
/// different amount, and after the key expired. Then the service's four
/// layers, one fault each.
pub fn side_effects() -> Value {
    let mut no_key = ExternalApi::new("ch");
    let a = no_key.call(None, "acct-1", 500, 0);
    let b = no_key.call(None, "acct-1", 500, 30_000);
    let mut keyed = ExternalApi::new("ch");
    let mut steps = Vec::new();
    let mut step = |api: &mut ExternalApi, what: &str, amount: i64, at: u64| {
        let r = api.call(Some("p-1"), "acct-1", amount, at);
        let s = match &r {
            ApiResult::Done(id) => format!("charged ({id})"),
            ApiResult::Replayed(id) => format!("replayed ({id}), no new charge"),
            ApiResult::Conflict => "409: key used for a different request".to_string(),
        };
        steps.push(json!({"call": what, "result": s}));
    };
    step(&mut keyed, "charge 500, response lost", 500, 0);
    step(&mut keyed, "retry after 30 s, same key", 500, 30_000);
    step(&mut keyed, "same key, amount 900 (a bug)", 900, 31_000);
    step(
        &mut keyed,
        "retry 25 h later, key expired",
        500,
        DAY_MS + 3_600_000,
    );

    // The service's layers.
    let mut pl = Pipeline::new(4, 2);
    let mut rows = Vec::new();
    let mut req = |pl: &mut Pipeline, what: &str, key: &str, p: Payment| {
        let o = pl.pay(key, &p);
        let (outcome, caught) = match &o {
            Outcome::Applied(r) => ("201 applied", r.caught.clone()),
            Outcome::Replayed(r) => ("200 replayed", r.caught.clone()),
            Outcome::AlreadyApplied(r) => ("200 already applied", r.caught.clone()),
            Outcome::Conflict => ("409 conflict", vec![]),
            Outcome::Unavailable(_) => ("503", vec![]),
        };
        let caught: Vec<String> = caught
            .iter()
            .map(|(l, n)| format!("{} x{n}", l.as_str()))
            .collect();
        rows.push(json!({"request": what, "outcome": outcome, "caught_by": caught}));
    };
    req(&mut pl, "pay p-1 (500)", "p-1", pay("p-1", "acct-1", 500));
    req(
        &mut pl,
        "client retries p-1, same key",
        "p-1",
        pay("p-1", "acct-1", 500),
    );
    req(
        &mut pl,
        "same key, different amount",
        "p-1",
        pay("p-1", "acct-1", 900),
    );
    req(
        &mut pl,
        "p-1 again from another device (new key)",
        "dev-2",
        pay("p-1", "acct-1", 500),
    );
    pl.faults.lose_ack = 1;
    req(
        &mut pl,
        "pay p-2, broker ack lost",
        "p-2",
        pay("p-2", "acct-2", 300),
    );
    pl.faults.card_timeout = 1;
    req(
        &mut pl,
        "pay p-3, card response lost",
        "p-3",
        pay("p-3", "acct-3", 200),
    );
    pl.faults.crash_before_commit = 1;
    req(
        &mut pl,
        "pay p-4, sink crashes before offset commit",
        "p-4",
        pay("p-4", "acct-4", 100),
    );
    json!({
        "card_without_key": {"charges": no_key.effects().len(), "charged_cents": no_key.total(),
                             "first": a.effect_id(), "retry": b.effect_id()},
        "card_with_key": {"steps": steps, "charges": keyed.effects().len(),
                          "charged_cents": keyed.total(), "conflicts": keyed.conflicts},
        "service_layers": rows,
        "service_totals": {"ledger_cents": pl.ledger().total(), "card_cents": pl.card().total(),
                           "card_charges": pl.card().effects().len(), "applied": pl.totals().applied},
    })
}

fn report_json(r: &Report) -> Value {
    json!({
        "name": r.name, "payments": r.payments, "applied": r.applied,
        "losses": r.losses, "duplicates": r.duplicates, "double_charges": r.double_charges,
        "ledger_error_cents": r.ledger_error_cents,
        "p50_us": r.p50_us, "p95_us": r.p95_us, "p99_us": r.p99_us,
        "ops_per_payment": round_to(r.ops_per_payment, 2),
        "produce_requests": r.produce_requests, "producer_retries": r.producer_retries,
        "broker_deduplicated": r.broker_deduplicated, "fenced": r.fenced,
        "payments_log_dups": r.payments_log_dups, "entries_log_dups": r.entries_log_dups,
        "txn_requests": r.txn_requests, "markers": r.markers, "aborted_txns": r.aborted_txns,
        "aborted_applied": r.aborted_applied, "sink_deduplicated": r.sink_deduplicated,
        "inbox_peak_rows": r.inbox_peak_rows, "inbox_evicted": r.inbox_evicted,
        "card_replays": r.card_replays, "rebalances": r.rebalances,
        "hottest_partition_load_pct": round_to(r.hottest_partition_load_pct, 1),
    })
}

/// Example 6: dedupe state must move with the partition. Two sinks own
/// four partitions; sink-1 applies offsets 0..4 of partition 3 and commits
/// only up to 2; a third sink joins and partition 3 moves to it.
pub fn rebalance() -> Value {
    let members = |n: usize| (0..n).map(|i| format!("sink-{i}")).collect::<Vec<_>>();
    let mut g = ConsumerGroup::new(4, &members(2));
    let before = g.assignment.clone();
    let moves: Vec<Value> = g
        .rebalance(&members(3))
        .iter()
        .map(|m| json!({"partition": m.partition, "from": m.from, "to": m.to}))
        .collect();
    let input: Vec<Payment> = (0..4)
        .map(|i| pay(&format!("p-{i}"), "acct-3", 100))
        .collect();
    let replay = |moved_state: bool| {
        // The old owner's state for partition 3.
        let mut old = Shard::new(3, Inbox::unbounded());
        for (off, p) in input.iter().enumerate() {
            apply(&mut old, off as u64, p, Dedupe::Inbox);
        }
        let committed = 2u64;
        // The new owner starts at the committed offset with either the
        // partition's shard or its own empty one.
        let mut new = if moved_state {
            old.clone()
        } else {
            Shard::new(3, Inbox::unbounded())
        };
        let base = if moved_state {
            0
        } else {
            old.balance("acct-3")
        };
        let applied: Vec<bool> = input
            .iter()
            .enumerate()
            .skip(committed as usize)
            .map(|(off, p)| apply(&mut new, off as u64, p, Dedupe::Inbox))
            .collect();
        json!({"restart_at_offset": committed, "applied_again": applied,
               "acct_3_cents": base + new.balance("acct-3"), "expected_cents": 400})
    };
    let w = standard_workload();
    let strategies = standard_strategies();
    let pick = |name: &str| {
        strategies
            .iter()
            .find(|s| s.name == name)
            .expect(name)
            .clone()
    };
    let moved = simulate(&w, &pick("at-least-once + inbox"));
    let not_moved = simulate(&w, &pick("inbox not moved on rebalance"));
    json!({
        "assignment_before": before,
        "assignment_after": g.assignment,
        "generation": g.generation,
        "moves": moves,
        "state_moves_with_partition": replay(true),
        "state_stays_on_old_consumer": replay(false),
        "simulation_same_faults": {
            "with_partition": {"duplicates": moved.duplicates, "rebalances": moved.rebalances,
                               "sink_deduplicated": moved.sink_deduplicated},
            "consumer_local": {"duplicates": not_moved.duplicates, "rebalances": not_moved.rebalances,
                               "sink_deduplicated": not_moved.sink_deduplicated},
        },
    })
}

/// The load test: every strategy under the same fault schedule, then the
/// dedupe window, transaction interval and partition sweeps, and capacity.
pub fn loadtest() -> Value {
    let (w, reports) = run_standard();
    let f = &w.faults;
    let windows = window_sweep(
        &w,
        &[Some(16), Some(64), Some(256), Some(1024), Some(4096), None],
    );
    let txn = txn_interval_sweep(&w, &[10, 100, 1000]);
    let parts = partition_sweep(&w, 4_000.0, 400, &[(1, 0.0), (4, 0.0), (16, 0.0), (4, 0.5)]);
    let capacity: Vec<Value> = [
        (2_000.0, 60.0),
        (2_000.0, 86_400.0),
        (20_000.0, 86_400.0),
        (200_000.0, 86_400.0),
        (200_000.0, 604_800.0),
    ]
    .iter()
    .map(|&(rate, win)| {
        let b = inbox_bytes(rate, win);
        json!({"rate_per_s": rate as u64, "window_s": win as u64,
                   "rows": (rate * win) as u64, "bytes": b,
                   "gib": round_to(b as f64 / (1u64 << 30) as f64, 2)})
    })
    .collect();
    json!({
        "workload": {
            "seed": w.seed, "duration_s": w.duration_ms / 1000, "drain_s": w.drain_ms / 1000,
            "rate_per_s": w.rate_per_s, "partitions": w.partitions, "accounts": w.accounts,
            "client_resubmit_pct": w.client_resubmit * 100.0,
            "request_loss_pct": w.request_loss * 100.0, "ack_loss_pct": w.ack_loss * 100.0,
            "card_response_loss_pct": w.card_loss * 100.0,
            "rtt_ms": w.rtt_ms, "request_timeout_ms": w.request_timeout_ms,
            "commit_ms": w.commit_ms, "txn_ms": w.txn_ms, "sink_instances": w.sink_instances,
        },
        "faults": {
            "zombie_producer_at_ms": f.zombie_at, "zombie_pause_ms": f.zombie_ms,
            "broker_failover_at_ms": f.failover_at.map(|x| x.0),
            "broker_failover_partition": f.failover_at.map(|x| x.1),
            "processor_crash_at_ms": f.processor_crash_at,
            "sink_crash_at_ms": f.sink_crash_at,
            "sink_pause_at_ms": f.sink_pause_at, "sink_pause_ms": f.pause_ms,
        },
        "strategies": reports.iter().map(report_json).collect::<Vec<_>>(),
        "window_sweep": windows.iter().map(|(win, r)| json!({
            "window_per_partition": win, "duplicates": r.duplicates,
            "inbox_peak_rows": r.inbox_peak_rows, "inbox_evicted": r.inbox_evicted,
            "inbox_bytes": r.inbox_peak_rows * INBOX_ENTRY_BYTES,
        })).collect::<Vec<_>>(),
        "txn_interval_sweep": txn.iter().map(|(ms, r)| json!({
            "txn_ms": ms, "p50_us": r.p50_us, "p95_us": r.p95_us, "p99_us": r.p99_us,
            "ops_per_payment": round_to(r.ops_per_payment, 2), "markers": r.markers,
            "duplicates": r.duplicates, "losses": r.losses,
        })).collect::<Vec<_>>(),
        "partition_sweep": parts.iter().map(|(n, hot, r)| json!({
            "partitions": n, "hot_share": hot, "rate_per_s": 4000, "apply_us": 400,
            "p50_us": r.p50_us, "p99_us": r.p99_us,
            "hottest_partition_load_pct": round_to(r.hottest_partition_load_pct, 1),
            "not_applied_by_end": r.losses, "duplicates": r.duplicates,
        })).collect::<Vec<_>>(),
        "capacity": capacity,
    })
}
