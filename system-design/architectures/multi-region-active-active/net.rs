//! The simulated wide-area network: one-way latency, jitter and loss per
//! region pair, partitions, and the latency from each client location to
//! each region.
//!
//! The numbers are round figures in the range public cloud latency
//! dashboards show (a Mumbai, Ireland, Virginia triangle): about 120 ms round
//! trip between ap-south and eu-west, 80 ms between eu-west and us-east and
//! 190 ms between ap-south and us-east, plus an exponential jitter. Inside a
//! region the cost of a request is the region's service time (see
//! [`crate::geo`]). Every draw comes from one seeded generator, so a run is
//! the same on every machine.
//!
//! Each directed link is FIFO by default, like the one long-lived TCP
//! connection a replication stream runs over: a message never overtakes an
//! earlier one on the same link. Turning `fifo` off lets jitter reorder
//! messages, which the replication protocol must (and does) survive.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::SplitMix64;
use crate::store::N;

/// Client locations (each is nearest to the region with the same index).
pub const LOCATIONS: [&str; N] = ["india", "europe", "us"];

/// The index of a location name.
pub fn location_index(name: &str) -> Option<usize> {
    LOCATIONS.iter().position(|l| *l == name)
}

/// One-way latency between regions, microseconds (symmetric).
pub const REGION_ONE_WAY_US: [[u64; N]; N] = [
    [0, 60_000, 95_000],
    [60_000, 0, 40_000],
    [95_000, 40_000, 0],
];

/// One-way latency from a client location to a region, microseconds.
pub const CLIENT_ONE_WAY_US: [[u64; N]; N] = [
    [4_000, 62_000, 98_000],
    [62_000, 5_000, 42_000],
    [98_000, 42_000, 4_000],
];

/// One directed link between two regions.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Link {
    /// Base one-way latency.
    pub base_us: u64,
    /// Mean of the exponential jitter added to every message.
    pub jitter_us: u64,
    /// Probability that a message is lost.
    pub loss: f64,
    /// Cut: every message is lost.
    pub partitioned: bool,
}

/// The network between the regions.
#[derive(Debug, Clone)]
pub struct Net {
    links: [[Link; N]; N],
    client_jitter_us: u64,
    rng: SplitMix64,
    last_arrival: [[u64; N]; N],
    /// Deliver messages on each link in the order they were sent.
    pub fifo: bool,
    /// Messages sent between regions.
    pub sent: u64,
    /// Messages lost (loss or partition).
    pub dropped: u64,
    /// Bytes sent per directed region pair (what the cloud bill counts).
    pub bytes: [[u64; N]; N],
}

impl Net {
    /// The lesson's network: [`REGION_ONE_WAY_US`] with 1.5 ms mean jitter
    /// and no loss.
    pub fn new(seed: u64) -> Self {
        let mut links = [[Link {
            base_us: 0,
            jitter_us: 0,
            loss: 0.0,
            partitioned: false,
        }; N]; N];
        for (a, row) in links.iter_mut().enumerate() {
            for (b, l) in row.iter_mut().enumerate() {
                l.base_us = REGION_ONE_WAY_US[a][b];
                l.jitter_us = if a == b { 0 } else { 1_500 };
            }
        }
        Net {
            links,
            client_jitter_us: 500,
            rng: SplitMix64::new(seed ^ 0x6E65_7477_6F72_6B00),
            last_arrival: [[0; N]; N],
            fifo: true,
            sent: 0,
            dropped: 0,
            bytes: [[0; N]; N],
        }
    }

    /// The link from `a` to `b`.
    pub fn link(&self, a: usize, b: usize) -> Link {
        self.links[a][b]
    }

    /// Set the loss probability on both directions between `a` and `b`.
    pub fn set_loss(&mut self, a: usize, b: usize, p: f64) {
        self.links[a][b].loss = p;
        self.links[b][a].loss = p;
    }

    /// Set the base one-way latency on both directions (a slow link).
    pub fn set_latency(&mut self, a: usize, b: usize, one_way_us: u64) {
        self.links[a][b].base_us = one_way_us;
        self.links[b][a].base_us = one_way_us;
    }

    /// Cut every link between a region in `side_a` and one in `side_b`.
    pub fn partition(&mut self, side_a: &[usize], side_b: &[usize]) {
        for &a in side_a {
            for &b in side_b {
                self.links[a][b].partitioned = true;
                self.links[b][a].partitioned = true;
            }
        }
    }

    /// Heal every partition.
    pub fn heal(&mut self) {
        for row in self.links.iter_mut() {
            for l in row.iter_mut() {
                l.partitioned = false;
            }
        }
    }

    /// Can `a` reach `b` right now (ignoring random loss)?
    pub fn connected(&self, a: usize, b: usize) -> bool {
        a == b || !self.links[a][b].partitioned
    }

    /// True when any link is cut.
    pub fn any_partition(&self) -> bool {
        self.links.iter().flatten().any(|l| l.partitioned)
    }

    /// Send `bytes` from `a` to `b` at time `now_us`: when it arrives, or
    /// `None` if it is lost.
    pub fn send(&mut self, now_us: u64, a: usize, b: usize, bytes: u64) -> Option<u64> {
        let l = self.links[a][b];
        self.sent += 1;
        self.bytes[a][b] += bytes;
        // Draw both numbers every time so one lost message does not shift
        // every later delay.
        let lost = self.rng.chance(l.loss);
        let jitter = self.rng.exp(l.jitter_us as f64) as u64;
        if l.partitioned || lost {
            self.dropped += 1;
            return None;
        }
        let mut at = now_us + l.base_us + jitter;
        if self.fifo {
            at = at.max(self.last_arrival[a][b]);
            self.last_arrival[a][b] = at;
        }
        Some(at)
    }

    /// A one-way trip between a client location and a region.
    pub fn client_trip(&mut self, loc: usize, region: usize) -> u64 {
        CLIENT_ONE_WAY_US[loc][region] + self.rng.exp(self.client_jitter_us as f64) as u64
    }

    /// The base round trip between two regions.
    pub fn rtt_us(&self, a: usize, b: usize) -> u64 {
        self.links[a][b].base_us + self.links[b][a].base_us
    }

    /// Total cross-region bytes sent.
    pub fn total_bytes(&self) -> u64 {
        self.bytes.iter().flatten().sum()
    }
}

/// The region nearest to a client location.
pub fn nearest(loc: usize) -> usize {
    (0..N)
        .min_by_key(|&r| CLIENT_ONE_WAY_US[loc][r])
        .expect("regions")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn latency_matrix_is_symmetric_and_nearest_is_the_same_index() {
        for a in 0..N {
            assert_eq!(nearest(a), a);
            for b in 0..N {
                assert_eq!(REGION_ONE_WAY_US[a][b], REGION_ONE_WAY_US[b][a]);
            }
        }
        let n = Net::new(1);
        assert_eq!(n.rtt_us(0, 1), 120_000);
        assert_eq!(n.rtt_us(1, 2), 80_000);
        assert_eq!(location_index("us"), Some(2));
    }

    #[test]
    fn partitions_and_loss_drop_messages() {
        let mut n = Net::new(7);
        let d = n.send(1_000, 0, 1, 100).unwrap();
        assert!((61_000..91_000).contains(&d), "{d}");
        n.partition(&[0], &[1, 2]);
        assert!(n.send(0, 0, 1, 100).is_none() && n.send(0, 2, 0, 100).is_none());
        assert!(n.send(0, 1, 2, 100).is_some());
        assert!(!n.connected(0, 2) && n.connected(1, 2) && n.any_partition());
        n.heal();
        assert!(!n.any_partition());
        n.set_loss(1, 2, 1.0);
        assert!(n.send(0, 2, 1, 10).is_none());
        assert_eq!((n.sent, n.dropped), (5, 3));
        assert_eq!(n.total_bytes(), 410);
        n.set_latency(0, 2, 10);
        assert_eq!(n.link(2, 0).base_us, 10);
        assert!(n.client_trip(0, 0) >= 4_000);
    }

    #[test]
    fn fifo_links_never_reorder_and_non_fifo_can() {
        let reorders = |fifo: bool| {
            let mut n = Net::new(3);
            n.fifo = fifo;
            let mut last = 0;
            let mut count = 0;
            for t in 0..2_000u64 {
                let at = n.send(t * 1_000, 0, 1, 1).unwrap();
                if at < last {
                    count += 1;
                }
                last = last.max(at);
            }
            count
        };
        assert_eq!(reorders(true), 0);
        assert!(reorders(false) > 0);
    }
}
