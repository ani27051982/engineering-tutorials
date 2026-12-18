//! Why exactly-once **delivery** is impossible over a network that can lose
//! messages, checked exhaustively for every sender strategy up to a
//! horizon, and why exactly-once **processing** is not.
//!
//! The model. A sender must get one message to a receiver. Time is split
//! into `H` rounds. In each round the sender decides, from what it has
//! observed so far, whether to send a copy. The network then does one of
//! three things to a copy: loses it (`Lost`), delivers it and loses the
//! acknowledgement (`AckLost`), or delivers it and the ack (`Delivered`).
//! The sender observes only `Ack` or `Silence` per round. The receiver
//! hands every copy it gets to the application (that is what *delivery*
//! means) and acknowledges it.
//!
//! The argument (the same one as the Two Generals problem). Take any
//! strategy and the first round it sends in. If the copy is `Lost` and the
//! sender never sends again, the message is delivered 0 times. So a strategy
//! that never loses must send again after `Silence`. But `Silence` after
//! `Lost` and `Silence` after `AckLost` look the same to the sender, and
//! after `AckLost` the second copy is a second delivery. Every strategy
//! therefore has an execution with 0 deliveries or one with 2 or more.
//! [`check`] does not rely on the argument: it enumerates every strategy
//! (every function from observation histories to send or wait, `2^(2^H - 1)`
//! of them) and every network behaviour, and counts.
//!
//! The way out. Give the receiver memory: it remembers the message id and
//! hands a copy to the application only once. Deliveries can still be 2,
//! but **processing** is exactly once in every execution where at least one
//! copy arrives, and a sender that retries until acked makes sure one does
//! whenever the network delivers something eventually. That is the whole of
//! "exactly-once" in real systems: at-least-once delivery plus
//! deduplication (or an atomic commit that has the same effect).
//!
//! Author: Animesh Kumar Dubey

/// What the network does to one copy.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Net {
    /// The copy never arrives.
    Lost,
    /// The copy arrives, its ack does not.
    AckLost,
    /// Copy and ack arrive.
    Delivered,
}

impl Net {
    /// The name.
    pub fn as_str(&self) -> &'static str {
        match self {
            Net::Lost => "lost",
            Net::AckLost => "ack lost",
            Net::Delivered => "delivered",
        }
    }
}

/// A sender strategy: one bit per observation history (send or wait).
/// Histories of length `L` are numbered `2^L - 1 + bits` (oldest
/// observation in the lowest bit, 1 = ack).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Strategy(pub u64);

impl Strategy {
    /// Whether to send after `history` (`len` observations).
    pub fn sends(&self, len: u32, history: u64) -> bool {
        let idx = (1u64 << len) - 1 + history;
        (self.0 >> idx) & 1 == 1
    }

    /// "Send, and send again after every silence": retry until acked.
    pub fn retry_until_ack(horizon: u32) -> Strategy {
        let mut bits = 0u64;
        for len in 0..horizon {
            for h in 0..(1u64 << len) {
                if h == 0 {
                    // No ack seen yet (an ack sets a bit, which stays set
                    // in the history), so send.
                    bits |= 1 << ((1u64 << len) - 1 + h);
                }
            }
        }
        Strategy(bits)
    }

    /// "Send once in the first round and never again".
    pub fn send_once() -> Strategy {
        Strategy(1)
    }
}

/// One execution: the network's choice for each copy sent.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Execution {
    /// The network's choice per copy, in order.
    pub copies: Vec<Net>,
    /// Copies the receiver got (deliveries).
    pub deliveries: u32,
    /// What the sender observed per round (`ack` or `silence`).
    pub observed: Vec<&'static str>,
}

/// Every execution of `s` over `horizon` rounds in which the network loses
/// at most `max_losses` messages (a lost copy and a lost ack each count as
/// one loss).
pub fn executions(s: Strategy, horizon: u32, max_losses: u32) -> Vec<Execution> {
    let mut out = Vec::new();
    walk(
        s,
        horizon,
        max_losses,
        0,
        0,
        &mut Vec::new(),
        &mut Vec::new(),
        0,
        &mut out,
    );
    out
}

#[allow(clippy::too_many_arguments)]
fn walk(
    s: Strategy,
    horizon: u32,
    budget: u32,
    round: u32,
    history: u64,
    copies: &mut Vec<Net>,
    observed: &mut Vec<&'static str>,
    deliveries: u32,
    out: &mut Vec<Execution>,
) {
    if round == horizon {
        out.push(Execution {
            copies: copies.clone(),
            deliveries,
            observed: observed.clone(),
        });
        return;
    }
    if !s.sends(round, history) {
        observed.push("silence");
        walk(
            s,
            horizon,
            budget,
            round + 1,
            history,
            copies,
            observed,
            deliveries,
            out,
        );
        observed.pop();
        return;
    }
    for net in [Net::Lost, Net::AckLost, Net::Delivered] {
        let cost = u32::from(net != Net::Delivered);
        if cost > budget {
            continue;
        }
        let ack = net == Net::Delivered;
        copies.push(net);
        observed.push(if ack { "ack" } else { "silence" });
        walk(
            s,
            horizon,
            budget - cost,
            round + 1,
            history | (u64::from(ack) << round),
            copies,
            observed,
            deliveries + u32::from(net != Net::Lost),
            out,
        );
        copies.pop();
        observed.pop();
    }
}

/// The result of checking every strategy at one horizon and loss budget.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Check {
    /// Rounds.
    pub horizon: u32,
    /// Most messages the network may lose in one execution.
    pub max_losses: u32,
    /// Strategies enumerated.
    pub strategies: u64,
    /// Executions enumerated, over all strategies.
    pub executions: u64,
    /// Strategies with an execution that delivers 0 times.
    pub can_lose: u64,
    /// Strategies with an execution that delivers 2 or more times.
    pub can_duplicate: u64,
    /// Strategies that deliver exactly once in every execution.
    pub exactly_once_delivery: u64,
    /// Strategies that process exactly once in every execution when the
    /// receiver deduplicates by message id.
    pub exactly_once_processing: u64,
}

/// Enumerate every strategy for `horizon` rounds (`horizon <= 4`).
pub fn check(horizon: u32, max_losses: u32) -> Check {
    assert!((1..=4).contains(&horizon), "2^(2^H - 1) strategies");
    let bits = (1u64 << horizon) - 1;
    let mut c = Check {
        horizon,
        max_losses,
        strategies: 1 << bits,
        executions: 0,
        can_lose: 0,
        can_duplicate: 0,
        exactly_once_delivery: 0,
        exactly_once_processing: 0,
    };
    for table in 0..(1u64 << bits) {
        let ex = executions(Strategy(table), horizon, max_losses);
        c.executions += ex.len() as u64;
        let lose = ex.iter().any(|e| e.deliveries == 0);
        let dup = ex.iter().any(|e| e.deliveries >= 2);
        c.can_lose += u64::from(lose);
        c.can_duplicate += u64::from(dup);
        c.exactly_once_delivery += u64::from(!lose && !dup);
        // With dedupe the application sees min(deliveries, 1).
        c.exactly_once_processing += u64::from(!lose);
    }
    c
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn strategy_encoding() {
        let s = Strategy::retry_until_ack(3);
        assert!(s.sends(0, 0));
        assert!(s.sends(1, 0), "silence: send again");
        assert!(!s.sends(1, 1), "acked: stop");
        assert!(s.sends(2, 0));
        assert!(!s.sends(2, 2), "ack in round 2");
        assert!(Strategy::send_once().sends(0, 0));
        assert!(!Strategy::send_once().sends(1, 0));
    }

    #[test]
    fn the_two_witnesses() {
        let once = executions(Strategy::send_once(), 3, 3);
        let lost = once.iter().find(|e| e.copies == [Net::Lost]).unwrap();
        let ack_lost = once.iter().find(|e| e.copies == [Net::AckLost]).unwrap();
        assert_eq!((lost.deliveries, ack_lost.deliveries), (0, 1));
        assert_eq!(lost.observed, ack_lost.observed, "indistinguishable");
        let retry = executions(Strategy::retry_until_ack(3), 3, 3);
        assert!(retry
            .iter()
            .any(|e| e.deliveries == 2 && e.copies[0] == Net::AckLost));
        assert!(retry.iter().all(|e| e.deliveries <= 3));
        // With at most 2 losses in 3 rounds a retrying sender always gets one copy through.
        assert!(executions(Strategy::retry_until_ack(3), 3, 2)
            .iter()
            .all(|e| e.deliveries >= 1));
    }

    #[test]
    fn no_strategy_delivers_exactly_once_when_anything_can_be_lost() {
        for h in 1..=3 {
            for losses in 1..=h {
                let c = check(h, losses);
                assert_eq!(c.exactly_once_delivery, 0, "H={h} f={losses}");
                assert!(c.can_lose + c.can_duplicate >= c.strategies);
            }
            // A perfect network: sending once works.
            assert!(check(h, 0).exactly_once_delivery > 0);
        }
        // With dedupe at the receiver, the retrying strategies make it.
        assert!(check(3, 2).exactly_once_processing > 0);
        assert_eq!(
            check(2, 2).exactly_once_processing,
            0,
            "2 losses in 2 rounds: nothing helps"
        );
    }
}
