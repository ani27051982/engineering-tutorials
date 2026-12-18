//! Hybrid logical clocks (Kulkarni et al., 2014) and plain wall-clock
//! timestamps, the two ways this lesson orders writes for last-writer-wins.
//!
//! A timestamp is `(wall_us, logical, region)` compared in that order, so two
//! writes never tie. With [`ClockMode::Physical`] the timestamp is just the
//! region's (possibly skewed) wall clock. With [`ClockMode::Hybrid`] the
//! clock never goes backwards and never falls behind a timestamp it has
//! seen: receiving a replicated write moves it forward. So a write that was
//! made after reading another write always carries the larger timestamp,
//! even when its region's clock runs behind. HLC keeps causality; it does
//! not make concurrent writes safe (the lost update is still there).
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// A timestamp: wall-clock microseconds, a logical counter that breaks ties
/// inside one microsecond, and the region that made it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Default)]
pub struct Ts {
    /// Physical part (microseconds on the region's clock, or the largest
    /// seen).
    pub wall_us: u64,
    /// Logical part: counts events that share `wall_us`.
    pub logical: u32,
    /// Region index (last tie-breaker, so timestamps are unique).
    pub region: u8,
}

impl fmt::Display for Ts {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}.{}@{}", self.wall_us, self.logical, self.region)
    }
}

/// How a region stamps its writes.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ClockMode {
    /// The region's wall clock only (skew decides who wins).
    Physical,
    /// A hybrid logical clock.
    Hybrid,
}

impl ClockMode {
    /// `physical` or `hybrid`.
    pub fn as_str(self) -> &'static str {
        match self {
            ClockMode::Physical => "physical",
            ClockMode::Hybrid => "hybrid",
        }
    }
}

/// One region's clock. `skew_us` is added to the true (virtual) time to
/// give the region's wall clock; it may be negative.
#[derive(Debug, Clone)]
pub struct Clock {
    mode: ClockMode,
    region: u8,
    skew_us: i64,
    last: Ts,
}

impl Clock {
    /// A clock for `region` that reads `true time + skew_us`.
    pub fn new(mode: ClockMode, region: u8, skew_us: i64) -> Self {
        Clock {
            mode,
            region,
            skew_us,
            last: Ts {
                wall_us: 0,
                logical: 0,
                region,
            },
        }
    }

    /// The mode.
    pub fn mode(&self) -> ClockMode {
        self.mode
    }

    /// Change the skew (clock steps, NTP corrections).
    pub fn set_skew(&mut self, skew_us: i64) {
        self.skew_us = skew_us;
    }

    /// The wall clock at true time `now_us`.
    pub fn wall(&self, now_us: u64) -> u64 {
        (now_us as i64 + self.skew_us).max(0) as u64
    }

    /// The timestamp for a local event (a write) at true time `now_us`.
    pub fn tick(&mut self, now_us: u64) -> Ts {
        let pt = self.wall(now_us);
        let ts = match self.mode {
            ClockMode::Physical => Ts {
                wall_us: pt,
                logical: 0,
                region: self.region,
            },
            ClockMode::Hybrid => {
                if pt > self.last.wall_us {
                    Ts {
                        wall_us: pt,
                        logical: 0,
                        region: self.region,
                    }
                } else {
                    Ts {
                        wall_us: self.last.wall_us,
                        logical: self.last.logical + 1,
                        region: self.region,
                    }
                }
            }
        };
        self.last = ts;
        ts
    }

    /// Fold in a timestamp received from another region (replication). A
    /// physical clock ignores it; a hybrid clock moves past it.
    pub fn observe(&mut self, now_us: u64, remote: Ts) {
        if self.mode == ClockMode::Physical {
            return;
        }
        let pt = self.wall(now_us);
        let wall = pt.max(self.last.wall_us).max(remote.wall_us);
        let logical = if wall == self.last.wall_us && wall == remote.wall_us {
            self.last.logical.max(remote.logical) + 1
        } else if wall == self.last.wall_us {
            self.last.logical + 1
        } else if wall == remote.wall_us {
            remote.logical + 1
        } else {
            0
        };
        self.last = Ts {
            wall_us: wall,
            logical,
            region: self.region,
        };
    }

    /// How far the hybrid clock is ahead of the region's wall clock (the
    /// quantity to alert on: it grows when one region's clock runs fast).
    pub fn drift_us(&self, now_us: u64) -> u64 {
        self.last.wall_us.saturating_sub(self.wall(now_us))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn physical_clock_follows_skew() {
        let mut c = Clock::new(ClockMode::Physical, 1, -100_000);
        assert_eq!(c.tick(1_000_000).wall_us, 900_000);
        c.observe(
            1_000_000,
            Ts {
                wall_us: 5_000_000,
                logical: 0,
                region: 0,
            },
        );
        assert_eq!(c.tick(1_000_001).wall_us, 900_001, "ignores remote");
    }

    #[test]
    fn hybrid_clock_is_monotonic_and_moves_past_what_it_saw() {
        let mut c = Clock::new(ClockMode::Hybrid, 1, -100_000);
        let a = c.tick(1_000_000);
        let b = c.tick(1_000_000);
        assert!(b > a && b.logical == 1);
        let remote = Ts {
            wall_us: 5_000_000,
            logical: 7,
            region: 0,
        };
        c.observe(1_000_010, remote);
        let d = c.tick(1_000_020);
        assert!(d > remote, "{d} must follow {remote}");
        assert_eq!((d.wall_us, d.logical), (5_000_000, 9));
        assert_eq!(c.drift_us(1_000_020), 4_099_980);
        // Once the wall clock passes it again, the logical part resets.
        let e = c.tick(5_200_000);
        assert_eq!((e.wall_us, e.logical), (5_100_000, 0));
    }

    #[test]
    fn timestamps_order_by_wall_then_logical_then_region() {
        let t = |w, l, r| Ts {
            wall_us: w,
            logical: l,
            region: r,
        };
        assert!(t(1, 9, 9) < t(2, 0, 0));
        assert!(t(1, 1, 9) < t(1, 2, 0));
        assert!(t(1, 1, 0) < t(1, 1, 1));
        assert_eq!(t(3, 4, 2).to_string(), "3.4@2");
        assert_eq!(ClockMode::Hybrid.as_str(), "hybrid");
    }
}
