//! The invalidation bus: how a write on one application instance reaches
//! the L1 near caches of all the others.
//!
//! After a write commits, the writer publishes `(key, new version)` on a
//! pub/sub channel (Redis pub/sub, a Kafka topic, NATS, a gossip layer)
//! that every instance subscribes to. Each subscriber drops its L1 entry if
//! it is older than the message. That is fast (milliseconds) but it is
//! **at-most-once** in practice: a subscriber that is reconnecting, paused
//! by a long GC or slow enough to have its buffer cut never gets the
//! message. Then the entry is stale until its L1 TTL expires, which is why
//! L1 has a short TTL: the TTL is the upper bound on staleness, the bus is
//! the common case.
//!
//! [`Bus::publish`] decides, for one message, when each subscriber gets it
//! (a base delay plus an exponential tail) or whether it is lost (a loss
//! rate, plus explicit "drop the next N messages to instance i" rules for
//! tests and demos). Delivery itself is the caller's job: the simulation
//! schedules an event, the HTTP service applies it at once.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::SplitMix64;

/// One invalidation message.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Invalidation {
    /// The key written.
    pub key: u64,
    /// The version the write committed.
    pub version: u64,
    /// The instance that wrote it (it updates its own L1 directly).
    pub from: usize,
}

/// Settings of the bus.
#[derive(Debug, Clone)]
pub struct BusConfig {
    /// Fixed part of the delivery delay.
    pub base_delay_us: u64,
    /// Mean of the exponential part of the delay.
    pub mean_extra_delay_us: f64,
    /// Probability that one delivery is lost.
    pub loss: f64,
    /// Seed.
    pub seed: u64,
}

impl Default for BusConfig {
    fn default() -> Self {
        BusConfig {
            base_delay_us: 1_000,
            mean_extra_delay_us: 4_000.0,
            loss: 0.002,
            seed: 3,
        }
    }
}

/// Counters of the bus.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct BusStats {
    /// Messages published.
    pub published: u64,
    /// Deliveries planned (subscribers that will get it).
    pub delivered: u64,
    /// Deliveries lost.
    pub dropped: u64,
}

/// The bus.
#[derive(Debug, Clone)]
pub struct Bus {
    cfg: BusConfig,
    rng: SplitMix64,
    drop_next: Vec<u64>, // per subscriber
    stats: BusStats,
}

impl Bus {
    /// A bus with `subscribers` instances.
    pub fn new(cfg: BusConfig, subscribers: usize) -> Self {
        Bus {
            rng: SplitMix64::new(cfg.seed),
            cfg,
            drop_next: vec![0; subscribers],
            stats: BusStats::default(),
        }
    }

    /// The counters.
    pub fn stats(&self) -> &BusStats {
        &self.stats
    }

    /// Lose the next `n` messages to subscriber `instance`.
    pub fn drop_next(&mut self, instance: usize, n: u64) {
        self.drop_next[instance] += n;
    }

    /// Publish `msg` at `now_us`: for every subscriber except the writer,
    /// `Some(delivery time)` or `None` if the message is lost for it.
    pub fn publish(&mut self, msg: Invalidation, now_us: u64) -> Vec<(usize, Option<u64>)> {
        self.stats.published += 1;
        let mut out = Vec::with_capacity(self.drop_next.len());
        for i in 0..self.drop_next.len() {
            if i == msg.from {
                continue;
            }
            let lost = if self.drop_next[i] > 0 {
                self.drop_next[i] -= 1;
                true
            } else {
                self.cfg.loss > 0.0 && self.rng.chance(self.cfg.loss)
            };
            if lost {
                self.stats.dropped += 1;
                out.push((i, None));
                continue;
            }
            let extra = if self.cfg.mean_extra_delay_us > 0.0 {
                self.rng.exp(self.cfg.mean_extra_delay_us) as u64
            } else {
                0
            };
            self.stats.delivered += 1;
            out.push((i, Some(now_us + self.cfg.base_delay_us + extra)));
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn delivers_to_everyone_but_the_writer() {
        let mut b = Bus::new(
            BusConfig {
                loss: 0.0,
                ..BusConfig::default()
            },
            5,
        );
        b.drop_next(3, 1);
        let msg = Invalidation {
            key: 1,
            version: 2,
            from: 0,
        };
        let d = b.publish(msg, 10_000);
        assert_eq!(d.len(), 4);
        assert!(d.iter().all(|(i, _)| *i != 0));
        assert_eq!(d[2], (3, None), "explicit drop");
        for (_, t) in d.iter().filter(|(i, _)| *i != 3) {
            assert!(t.unwrap() >= 11_000);
        }
        let again = b.publish(msg, 20_000);
        assert!(again.iter().all(|(_, t)| t.is_some()), "only one dropped");
        assert_eq!(
            b.stats(),
            &BusStats {
                published: 2,
                delivered: 7,
                dropped: 1
            }
        );
    }

    #[test]
    fn loss_rate_is_respected() {
        let mut b = Bus::new(
            BusConfig {
                loss: 0.01,
                ..BusConfig::default()
            },
            101,
        );
        for k in 0..1000 {
            b.publish(
                Invalidation {
                    key: k,
                    version: 2,
                    from: 0,
                },
                0,
            );
        }
        let s = b.stats();
        assert_eq!(s.delivered + s.dropped, 100_000);
        assert!((800..1200).contains(&s.dropped), "{}", s.dropped);
    }
}
