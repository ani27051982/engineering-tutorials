//! One test per bug that is easy to reintroduce. Each name says the bug.
//!
//! Author: Animesh Kumar Dubey

use exactly_once::broker::{
    AppendError, Appended, Batch, Broker, Isolation, Partition, ProducerMeta,
};
use exactly_once::external::{ApiResult, ExternalApi};
use exactly_once::http::Request;
use exactly_once::ledger::{apply, Dedupe, Inbox, Payment, Shard};
use exactly_once::pipeline::{Outcome, Pipeline};
use exactly_once::producer::{Producer, SendError};
use exactly_once::server::Service;
use exactly_once::sim::{simulate, standard_strategies, standard_workload, Report};
use exactly_once::txn::{Coordinator, TxnError};

fn batch(key: &str, pid: u64, seq: u64) -> Batch {
    Batch {
        records: vec![(key.into(), "acct-1:100".into())],
        producer: Some(ProducerMeta {
            pid,
            epoch: 0,
            base_seq: seq,
        }),
        transactional: false,
    }
}

fn pay(id: &str, amount: i64) -> Payment {
    Payment {
        id: id.into(),
        account: "acct-1".into(),
        amount,
    }
}

fn strategy(name: &str) -> Report {
    let s = standard_strategies()
        .into_iter()
        .find(|s| s.name == name)
        .expect(name);
    simulate(&standard_workload(), &s)
}

#[test]
fn regression_new_leader_forgets_producer_sequences() {
    let mut p = Partition::new(true);
    p.append(&batch("p-1", 7, 0)).unwrap();
    let mut forgetful = p.clone();
    assert_eq!(p.fail_over(true), 0);
    assert_eq!(p.append(&batch("p-1", 7, 0)), Ok(Appended::Duplicate(0)));
    assert_eq!(p.end(), 1);
    // The bug, kept callable so the difference stays visible.
    forgetful.fail_over(false);
    assert_eq!(forgetful.append(&batch("p-1", 7, 0)), Ok(Appended::New(1)));
}

#[test]
fn regression_long_batch_unknown_to_the_new_leader() {
    let mut p = Partition::new(true);
    let long = |seq: u64| Batch {
        records: vec![("p".into(), "acct-1:1".into()); 64],
        ..batch("", 7, seq)
    };
    for i in 0..6 {
        p.append(&long(64 * i)).unwrap();
    }
    p.fail_over(true);
    for i in 1..6 {
        assert_eq!(
            p.append(&long(64 * i)),
            Ok(Appended::Duplicate(64 * i)),
            "one of the last 5 batches, however long they are"
        );
    }
    assert_eq!(p.append(&long(0)), Err(AppendError::StaleSequence));
}

#[test]
fn regression_new_leader_forgets_that_a_zombie_was_fenced() {
    let mut broker = Broker::new();
    broker.create_topic("entries", 1, true);
    let mut coord = Coordinator::default();
    let mut old = Producer::transactional(&mut coord, &mut broker, "processor");
    let late = old.batch("entries", 0, vec![("zombie".into(), "x".into())]);
    // The partition is in the transaction, the batch still in the network.
    coord
        .add_partitions("processor", old.pid, old.epoch, &[("entries", 0)], 0)
        .unwrap();
    let mut new = Producer::transactional(&mut coord, &mut broker, "processor");
    broker.partition_mut("entries", 0).fail_over(true);
    assert_eq!(
        broker.append("entries", 0, &late),
        Err(AppendError::Fenced { current: 1 }),
        "the marker in the log carries the new epoch"
    );
    let b = new.batch("entries", 0, vec![("good".into(), "x".into())]);
    new.send(&mut coord, &mut broker, "entries", 0, &b, 1)
        .unwrap();
    new.end(&mut coord, &mut broker, true).unwrap();
    let seen = broker.fetch("entries", 0, 0, Isolation::ReadCommitted, 10);
    assert_eq!(seen.records.len(), 1);
    assert_eq!(seen.records[0].key, "good");
}

#[test]
fn regression_zombie_producer_not_fenced() {
    let mut broker = Broker::new();
    broker.create_topic("entries", 1, true);
    let mut coord = Coordinator::default();
    let mut old = Producer::transactional(&mut coord, &mut broker, "processor");
    let b = old.batch("entries", 0, vec![("p-1".into(), "x".into())]);
    old.send(&mut coord, &mut broker, "entries", 0, &b, 0)
        .unwrap();
    let mut new = Producer::transactional(&mut coord, &mut broker, "processor");
    assert_eq!(new.epoch, old.epoch + 1);
    let b = old.batch("entries", 0, vec![("p-2".into(), "x".into())]);
    let r = old.send(&mut coord, &mut broker, "entries", 0, &b, 1);
    assert!(
        matches!(
            r,
            Err(SendError::Append(AppendError::Fenced { current: 1 }))
        ),
        "{r:?}"
    );
    assert!(old.fenced);
    assert!(
        old.end(&mut coord, &mut broker, true).is_err(),
        "a fenced instance cannot commit"
    );
    let b = new.batch("entries", 0, vec![("p-1".into(), "x".into())]);
    new.send(&mut coord, &mut broker, "entries", 0, &b, 2)
        .unwrap();
    new.end(&mut coord, &mut broker, true).unwrap();
    let keys: Vec<String> = broker
        .fetch("entries", 0, 0, Isolation::ReadCommitted, 10)
        .records
        .into_iter()
        .map(|r| r.key)
        .collect();
    assert_eq!(
        keys,
        ["p-1"],
        "the zombie's first write was aborted, its second refused"
    );
}

#[test]
fn regression_inbox_written_in_separate_transaction() {
    let mut s = Shard::new(0, Inbox::unbounded());
    assert!(apply(&mut s, 0, &pay("p-1", 100), Dedupe::Inbox));
    assert_eq!(
        s.commits, 1,
        "ledger entry and inbox row in one local transaction"
    );
    assert_eq!(s.rows_written, 2);
    assert!(!apply(&mut s, 0, &pay("p-1", 100), Dedupe::Inbox));
    assert_eq!(s.balance("acct-1"), 100);
}

#[test]
fn regression_dedupe_state_not_moved_on_rebalance() {
    assert_eq!(strategy("at-least-once + inbox").duplicates, 0);
    let bug = strategy("inbox not moved on rebalance");
    assert!(bug.duplicates > 0 && bug.rebalances > 0, "{bug:?}");
}

#[test]
fn regression_read_uncommitted_sees_aborted_data() {
    let mut p = Partition::new(true);
    let mut b = batch("p-1", 9, 0);
    b.transactional = true;
    p.append(&b).unwrap();
    assert!(
        p.fetch(0, Isolation::ReadCommitted, 10).records.is_empty(),
        "open: held back by the LSO"
    );
    assert_eq!(p.last_stable_offset(), 0);
    p.write_marker(9, 0, false).unwrap();
    assert!(
        p.fetch(0, Isolation::ReadCommitted, 10).records.is_empty(),
        "aborted: never visible"
    );
    assert_eq!(p.fetch(0, Isolation::ReadUncommitted, 10).records.len(), 1);
    assert_eq!(
        p.fetch(0, Isolation::ReadCommitted, 10).next_offset,
        2,
        "the reader moves past it"
    );
    assert!(strategy("transactions, read_uncommitted sink").aborted_applied > 0);
}

#[test]
fn regression_retry_without_idempotency_key_double_charges() {
    let mut api = ExternalApi::new("ch");
    api.call(None, "acct-1", 500, 0);
    api.call(None, "acct-1", 500, 1);
    assert_eq!(api.effects().len(), 2);
    let mut api = ExternalApi::new("ch");
    assert!(matches!(
        api.call(Some("p-1"), "acct-1", 500, 0),
        ApiResult::Done(_)
    ));
    assert!(matches!(
        api.call(Some("p-1"), "acct-1", 500, 1),
        ApiResult::Replayed(_)
    ));
    assert_eq!(api.call(Some("p-1"), "acct-1", 900, 2), ApiResult::Conflict);
    assert_eq!(api.effects().len(), 1);
    // The service passes the payment id as the card key.
    let mut pl = Pipeline::new(2, 1);
    pl.faults.card_timeout = 3;
    pl.pay("p-1", &pay("p-1", 500));
    assert_eq!(pl.card().effects().len(), 1);
    assert_eq!(pl.card().replays, 3);
}

#[test]
fn regression_bounded_window_late_duplicate() {
    let mut s = Shard::new(0, Inbox::bounded(2));
    for (i, id) in ["p-1", "p-2", "p-3"].iter().enumerate() {
        apply(&mut s, i as u64, &pay(id, 100), Dedupe::Inbox);
    }
    assert!(!s.inbox.contains("p-1"), "evicted");
    assert!(
        apply(&mut s, 0, &pay("p-1", 100), Dedupe::Inbox),
        "the late duplicate gets through"
    );
    assert_eq!(s.balance("acct-1"), 400);
    assert!(strategy("inbox, window 256 per partition").duplicates > 0);
}

#[test]
fn regression_offset_commit_before_processing_loses() {
    // Only consumer faults: this producer never resends, so with a lossy
    // network most of what is missing would be the producer's.
    let mut w = standard_workload();
    (w.request_loss, w.ack_loss) = (0.0, 0.0);
    (w.faults.zombie_at, w.faults.failover_at) = (None, None);
    let r = simulate(&w, &standard_strategies()[0]);
    assert_eq!(r.name, "at-most-once");
    assert!(
        r.losses > 0,
        "a crash after committing and before applying loses payments"
    );
    assert_eq!(strategy("at-least-once").losses, 0);
}

#[test]
fn regression_marker_failure_kills_producer() {
    let mut broker = Broker::new();
    broker.create_topic("entries", 1, true);
    let mut coord = Coordinator::default();
    let mut p = Producer::transactional(&mut coord, &mut broker, "processor");
    let b = p.batch("entries", 0, vec![("p-1".into(), "x".into())]);
    p.send(&mut coord, &mut broker, "entries", 0, &b, 0)
        .unwrap();
    broker.partition_mut("entries", 0).set_available(false);
    let r = p.end(&mut coord, &mut broker, true);
    assert!(
        matches!(r, Err(SendError::Txn(TxnError::MarkerFailed(_)))),
        "{r:?}"
    );
    assert!(
        !p.fenced,
        "the decision is logged; the producer is not dead"
    );
    broker.partition_mut("entries", 0).set_available(true);
    assert_eq!(coord.retry_markers(&mut broker), 1);
    let b = p.batch("entries", 0, vec![("p-2".into(), "x".into())]);
    p.send(&mut coord, &mut broker, "entries", 0, &b, 1)
        .unwrap();
    p.end(&mut coord, &mut broker, true).unwrap();
    assert_eq!(
        broker
            .fetch("entries", 0, 0, Isolation::ReadCommitted, 10)
            .records
            .len(),
        2
    );
}

#[test]
fn regression_out_of_order_retry_cascade() {
    // A retried batch must not let later batches overtake it: before the
    // fix every lost request produced a chain of out-of-order rejections
    // and thousands of retries.
    let idem = strategy("idempotent producer");
    let alo = strategy("at-least-once");
    assert!(
        idem.producer_retries <= alo.producer_retries,
        "{} vs {}",
        idem.producer_retries,
        alo.producer_retries
    );
    assert!(idem.p50_us < 10_000, "p50 {} us", idem.p50_us);
}

#[test]
fn regression_coordinator_crash_after_prepare_loses_the_decision() {
    let mut broker = Broker::new();
    broker.create_topic("entries", 1, true);
    let mut coord = Coordinator::default();
    let mut p = Producer::transactional(&mut coord, &mut broker, "processor");
    let b = p.batch("entries", 0, vec![("p-1".into(), "x".into())]);
    p.send(&mut coord, &mut broker, "entries", 0, &b, 0)
        .unwrap();
    coord.prepare("processor", p.pid, p.epoch, true).unwrap();
    assert!(broker
        .fetch("entries", 0, 0, Isolation::ReadCommitted, 10)
        .records
        .is_empty());
    assert_eq!(coord.recover(&mut broker), 1);
    assert_eq!(
        broker
            .fetch("entries", 0, 0, Isolation::ReadCommitted, 10)
            .records
            .len(),
        1,
        "committed, not aborted"
    );
}

#[test]
fn regression_api_key_reused_for_a_different_payment_is_applied() {
    let mut pl = Pipeline::new(2, 1);
    assert!(matches!(pl.pay("k", &pay("p-1", 100)), Outcome::Applied(_)));
    assert_eq!(pl.pay("k", &pay("p-2", 100)), Outcome::Conflict);
    assert_eq!(pl.ledger().total(), 100);
}

#[test]
fn regression_payment_id_reused_for_another_account_is_credited() {
    // Another account is another partition, and its inbox has never seen the
    // payment id: only the service-wide check can refuse it.
    let mut pl = Pipeline::new(4, 2);
    pl.pay("k-0", &pay("p-1", 500));
    for i in 2..20 {
        let p = Payment {
            account: format!("acct-{i}"),
            ..pay("p-1", 100_000_000)
        };
        assert_eq!(pl.pay(&format!("k-{i}"), &p), Outcome::Conflict);
    }
    // The same account with another amount is not "already applied" either.
    assert_eq!(pl.pay("k-1", &pay("p-1", 900)), Outcome::Conflict);
    assert_eq!((pl.ledger().total(), pl.card().total()), (500, 500));
}

#[test]
fn regression_refused_payment_blocks_its_partition() {
    let mut pl = Pipeline::new(1, 1);
    pl.fail_over_slowly(0, 3);
    let p = pay("p-1", 100);
    assert!(matches!(pl.pay("p-1", &p), Outcome::Unavailable(_)));
    // The refused batch must not leave a gap in the sequence numbers.
    assert!(matches!(pl.pay("p-1", &p), Outcome::Applied(_)));
    assert!(matches!(
        pl.pay("p-2", &pay("p-2", 100)),
        Outcome::Applied(_)
    ));
}

#[test]
fn regression_expired_idempotency_keys_are_never_forgotten() {
    let mut api = ExternalApi::new("ch");
    api.key_ttl_ms = 1_000;
    for i in 0..10_000u64 {
        api.call(Some(&format!("k-{i}")), "acct-1", 1, i);
    }
    assert!(
        api.keys_held() <= 1_001,
        "keys older than the TTL are dropped: {}",
        api.keys_held()
    );
}

#[test]
fn regression_unbounded_metric_labels() {
    let svc = std::sync::Arc::new(Service::new(4, 2));
    let handler = svc.clone().handler();
    for i in 0..100 {
        let req = Request {
            method: "POST".into(),
            path: "/payments".into(),
            query: vec![],
            headers: vec![],
            body: format!(
                "{{\"payment_id\":\"x-{i}\",\"account\":\"acct-{i}\",\"amount_cents\":1}}"
            )
            .into_bytes(),
        };
        handler(&req);
        let junk = Request {
            method: "GET".into(),
            path: format!("/junk-{i}"),
            body: vec![],
            ..req
        };
        handler(&junk);
    }
    let text = svc.render_metrics();
    assert!(!text.contains("acct-") && !text.contains("junk-") && !text.contains("x-1"));
    assert_eq!(
        text.lines()
            .filter(|l| l.starts_with("eos_inbox_rows{"))
            .count(),
        4
    );
    assert!(
        text.lines()
            .filter(|l| l.starts_with("eos_http_requests_total{"))
            .count()
            <= 2
    );
}
