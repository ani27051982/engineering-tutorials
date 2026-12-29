//! The fault schedule on the simulation: every strategy, the same faults.
//!
//! Author: Animesh Kumar Dubey

use exactly_once::sim::{run_standard, simulate, standard_workload, Faults, Report, Workload};
use std::sync::OnceLock;

fn standard() -> &'static (Workload, Vec<Report>) {
    static R: OnceLock<(Workload, Vec<Report>)> = OnceLock::new();
    R.get_or_init(run_standard)
}

fn row(name: &str) -> &'static Report {
    standard()
        .1
        .iter()
        .find(|r| r.name == name)
        .unwrap_or_else(|| panic!("{name}"))
}

#[test]
fn every_payment_is_accounted_for() {
    for r in &standard().1 {
        assert_eq!(r.payments, standard().1[0].payments, "{}", r.name);
        assert_eq!(r.applied + r.losses, r.payments, "{}", r.name);
        assert!(r.p50_us <= r.p95_us && r.p95_us <= r.p99_us, "{}", r.name);
    }
}

#[test]
fn at_most_once_loses_and_at_least_once_duplicates() {
    assert!(row("at-most-once").losses > 500);
    let alo = row("at-least-once");
    assert_eq!(alo.losses, 0);
    assert!(alo.duplicates > 1000);
    assert!(alo.payments_log_dups > 0 && alo.entries_log_dups > 0);
}

#[test]
fn the_idempotent_producer_removes_only_producer_duplicates() {
    let idem = row("idempotent producer");
    assert!(idem.broker_deduplicated > 0);
    assert!(idem.duplicates < row("at-least-once").duplicates);
    assert!(idem.duplicates > 0, "consumer crashes still redeliver");
    // And a restarted producer is a new one to the broker: the zombie and
    // its replacement both wrote what was not acknowledged.
    assert!(idem.payments_log_dups > row("transactions (Kafka-style EOS)").payments_log_dups);
}

/// The two explanations in the guide that are easy to get wrong: which side
/// of the pipeline the losses and the duplicates come from.
#[test]
fn losses_and_duplicates_come_from_the_side_the_guide_names() {
    let run = |name: &str, change: &dyn Fn(&mut Workload)| {
        let mut w = standard_workload();
        change(&mut w);
        let s = exactly_once::sim::standard_strategies();
        simulate(&w, s.iter().find(|s| s.name == name).expect(name))
    };
    let consumers_only = |w: &mut Workload| {
        (w.request_loss, w.ack_loss) = (0.0, 0.0);
        (w.faults.zombie_at, w.faults.failover_at) = (None, None);
    };
    let producers_only = |w: &mut Workload| {
        w.faults.processor_crash_at = None;
        (w.faults.sink_crash_at, w.faults.sink_pause_at) = (None, None);
    };
    // At-most-once: committing first loses 16, never resending loses 941.
    let committing_first = run("at-most-once", &consumers_only).losses;
    let never_resending = run("at-most-once", &producers_only).losses;
    assert_eq!((committing_first, never_resending), (16, 941));
    assert_eq!(row("at-most-once").losses, 957);
    // The idempotent producer: 41 client resubmits in every run, 627 written
    // by both the zombie and its replacement, 336 redelivered to consumers.
    let idem = |change: &dyn Fn(&mut Workload)| run("idempotent producer", change).duplicates;
    let no_zombie = |w: &mut Workload| w.faults.zombie_at = None;
    let neither = |w: &mut Workload| {
        producers_only(w);
        no_zombie(w);
    };
    assert_eq!(idem(&neither), 41);
    assert_eq!(idem(&producers_only), 41 + 627);
    assert_eq!(idem(&no_zombie), 41 + 336);
    assert_eq!(row("idempotent producer").duplicates, 41 + 627 + 336);
}

#[test]
fn transactions_fence_the_zombie_and_hide_aborted_data() {
    let eos = row("transactions (Kafka-style EOS)");
    assert!(eos.fenced >= 1);
    // The processor adds no duplicates of its own: what is duplicated in
    // the entries log is exactly what clients resubmitted to the payments
    // topic (a new message, which no broker mechanism can recognise).
    assert_eq!(eos.entries_log_dups, eos.payments_log_dups);
    assert_eq!(eos.duplicates, eos.payments_log_dups);
    let alo = row("at-least-once");
    assert!(alo.entries_log_dups > alo.payments_log_dups);
    assert_eq!(eos.aborted_applied, 0);
    assert!(eos.aborted_txns > 0);
    let ru = row("transactions, read_uncommitted sink");
    assert!(
        ru.aborted_applied > 0,
        "read_uncommitted applies aborted data"
    );
    assert!(
        eos.p50_us > 10 * row("at-least-once").p50_us,
        "the price: latency of a transaction interval"
    );
}

#[test]
fn only_the_end_to_end_strategy_is_exact_including_the_card() {
    let e2e = row("end to end: EOS + inbox + keys");
    assert_eq!(
        (
            e2e.losses,
            e2e.duplicates,
            e2e.double_charges,
            e2e.ledger_error_cents
        ),
        (0, 0, 0, 0)
    );
    assert!(e2e.card_replays > 0);
    let inbox = row("at-least-once + inbox");
    assert_eq!(inbox.duplicates, 0);
    assert!(
        inbox.double_charges > 0,
        "the inbox does not protect the card"
    );
    assert!(row("inbox, window 256 per partition").duplicates > 0);
    assert!(row("inbox not moved on rebalance").duplicates > 0);
}

#[test]
fn without_faults_or_losses_every_strategy_is_exact() {
    let w = Workload {
        request_loss: 0.0,
        ack_loss: 0.0,
        card_loss: 0.0,
        client_resubmit: 0.0,
        duration_ms: 2_000,
        faults: Faults::none(),
        ..standard_workload()
    };
    for s in exactly_once::sim::standard_strategies() {
        let r = simulate(&w, &s);
        assert_eq!(
            (r.losses, r.duplicates, r.double_charges),
            (0, 0, 0),
            "{}",
            s.name
        );
    }
}
