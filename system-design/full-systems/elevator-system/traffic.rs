//! Passenger traffic: who arrives where, when, going to which floor.
//!
//! Elevator engineers describe traffic by its **rate** (people per five
//! minutes, as a percentage of the building's population) and its **mix**:
//!
//! * *incoming*: from the lobby up to a floor (arrivals at work);
//! * *outgoing*: from a floor down to the lobby (going home, going out);
//! * *interfloor*: between two upper floors (meetings, visits).
//!
//! Four standard patterns ([`Pattern`]) set both, and [`day_profile`]
//! strings them into a full working day (morning up-peak, lunch two-way,
//! evening down-peak, quiet interfloor in between and almost nothing at
//! night). Arrivals are a Poisson process with a seeded generator, so a
//! given seed always gives the same passengers.
//!
//! Author: Animesh Kumar Dubey

use crate::car::Floor;
use crate::rng::SplitMix64;

/// One passenger's trip.
#[derive(Debug, Clone, PartialEq)]
pub struct Trip {
    /// Arrival at the origin floor, seconds since midnight (or since the
    /// start of the run).
    pub at_s: f64,
    /// Origin floor.
    pub from: Floor,
    /// Destination floor.
    pub to: Floor,
    /// Body mass, kg (55 to 95, mean 75, the design mass per person in
    /// lift standards).
    pub mass_kg: f64,
}

/// A share of incoming, outgoing and interfloor trips (sums to 1).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Mix {
    /// Lobby to a floor.
    pub incoming: f64,
    /// A floor to the lobby.
    pub outgoing: f64,
    /// Floor to floor (the rest).
    pub interfloor: f64,
}

/// The four standard traffic patterns, plus a heavier up-peak (more
/// than a conventional group can carry) to find each algorithm's limit.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Pattern {
    /// Morning arrivals: almost everyone from the lobby up.
    UpPeak,
    /// The same morning, 25% busier.
    HeavyUpPeak,
    /// Lunch: people go out and come back at the same time.
    Lunch,
    /// Evening: almost everyone down to the lobby.
    DownPeak,
    /// Mid-morning and afternoon: floor to floor.
    Interfloor,
}

impl Pattern {
    /// All five, in the order the reports use.
    pub const ALL: [Pattern; 5] = [
        Pattern::UpPeak,
        Pattern::HeavyUpPeak,
        Pattern::Lunch,
        Pattern::DownPeak,
        Pattern::Interfloor,
    ];

    /// Name used in reports.
    pub fn name(self) -> &'static str {
        match self {
            Pattern::UpPeak => "up-peak",
            Pattern::HeavyUpPeak => "heavy up-peak",
            Pattern::Lunch => "lunch",
            Pattern::DownPeak => "down-peak",
            Pattern::Interfloor => "interfloor",
        }
    }

    /// The mix of trip types.
    pub fn mix(self) -> Mix {
        match self {
            Pattern::UpPeak | Pattern::HeavyUpPeak => Mix {
                incoming: 0.85,
                outgoing: 0.05,
                interfloor: 0.10,
            },
            Pattern::Lunch => Mix {
                incoming: 0.40,
                outgoing: 0.45,
                interfloor: 0.15,
            },
            Pattern::DownPeak => Mix {
                incoming: 0.05,
                outgoing: 0.85,
                interfloor: 0.10,
            },
            Pattern::Interfloor => Mix {
                incoming: 0.15,
                outgoing: 0.15,
                interfloor: 0.70,
            },
        }
    }

    /// Arrival rate, percent of the population per five minutes, at the
    /// height of the pattern (the rate the comparison runs at).
    pub fn rate_pct_5min(self) -> f64 {
        match self {
            Pattern::UpPeak => 6.0,
            Pattern::HeavyUpPeak => 7.5,
            Pattern::Lunch => 6.0,
            Pattern::DownPeak => 7.0,
            Pattern::Interfloor => 4.0,
        }
    }
}

/// One stretch of the day with a constant rate and mix.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Segment {
    /// Start, seconds since midnight.
    pub start_s: f64,
    /// End, seconds since midnight.
    pub end_s: f64,
    /// Arrival rate, percent of the population per five minutes.
    pub rate_pct_5min: f64,
    /// Mix of trip types.
    pub mix: Mix,
}

/// A working day in an office tower, hour by hour (rates in percent of
/// the population per five minutes).
pub fn day_profile() -> Vec<Segment> {
    let up = Pattern::UpPeak.mix();
    let lunch = Pattern::Lunch.mix();
    let down = Pattern::DownPeak.mix();
    let inter = Pattern::Interfloor.mix();
    let quiet = Mix {
        incoming: 0.3,
        outgoing: 0.3,
        interfloor: 0.4,
    };
    let rows: [(f64, f64, f64, Mix); 15] = [
        (0.0, 6.0, 0.05, quiet),
        (6.0, 7.0, 0.8, up),
        (7.0, 8.0, 3.0, up),
        (8.0, 8.5, 5.5, up),
        (8.5, 9.0, 6.0, up),
        (9.0, 10.0, 3.0, up),
        (10.0, 12.0, 2.5, inter),
        (12.0, 13.0, 5.5, lunch),
        (13.0, 14.0, 4.0, lunch),
        (14.0, 16.5, 2.5, inter),
        (16.5, 17.0, 4.0, down),
        (17.0, 18.0, 6.5, down),
        (18.0, 19.0, 3.0, down),
        (19.0, 22.0, 0.6, quiet),
        (22.0, 24.0, 0.05, quiet),
    ];
    rows.iter()
        .map(|&(a, b, r, m)| Segment {
            start_s: a * 3600.0,
            end_s: b * 3600.0,
            rate_pct_5min: r,
            mix: m,
        })
        .collect()
}

/// Draw one trip of the given mix in a building with `floors` floors
/// (floor 0 the lobby, people on floors 1 and up).
pub fn draw_trip(rng: &mut SplitMix64, at_s: f64, mix: Mix, floors: Floor) -> Trip {
    let upper = |r: &mut SplitMix64| 1 + r.below(floors as u64 - 1) as Floor;
    let u = rng.next_f64();
    let (from, to) = if u < mix.incoming {
        (0, upper(rng))
    } else if u < mix.incoming + mix.outgoing {
        (upper(rng), 0)
    } else {
        let a = upper(rng);
        let mut b = upper(rng);
        while b == a {
            b = upper(rng);
        }
        (a, b)
    };
    let mass_kg = 55.0 + 40.0 * rng.next_f64();
    Trip {
        at_s,
        from,
        to,
        mass_kg,
    }
}

/// Poisson arrivals over `segments` for a building of `population`.
pub fn generate(segments: &[Segment], population: u32, floors: Floor, seed: u64) -> Vec<Trip> {
    let mut rng = SplitMix64::new(seed);
    let mut out = Vec::new();
    for seg in segments {
        let per_s = population as f64 * seg.rate_pct_5min / 100.0 / 300.0;
        if per_s <= 0.0 {
            continue;
        }
        let mut t = seg.start_s;
        loop {
            t += rng.exp(1.0 / per_s);
            if t >= seg.end_s {
                break;
            }
            out.push(draw_trip(&mut rng, t, seg.mix, floors));
        }
    }
    out
}

/// `duration_s` of one pattern at its rate, starting at time 0.
pub fn pattern_trips(
    p: Pattern,
    population: u32,
    floors: Floor,
    duration_s: f64,
    seed: u64,
) -> Vec<Trip> {
    let seg = Segment {
        start_s: 0.0,
        end_s: duration_s,
        rate_pct_5min: p.rate_pct_5min(),
        mix: p.mix(),
    };
    generate(&[seg], population, floors, seed)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn patterns_have_the_right_mix_and_rate() {
        let trips = pattern_trips(Pattern::UpPeak, 3900, 40, 3600.0, 1);
        // 6% of 3,900 per 5 minutes = 234 per 5 min = 2,808 per hour.
        assert!((2600..3000).contains(&trips.len()), "{}", trips.len());
        let incoming = trips.iter().filter(|t| t.from == 0).count() as f64 / trips.len() as f64;
        assert!((incoming - 0.85).abs() < 0.03, "{incoming}");
        assert!(trips
            .iter()
            .all(|t| t.from != t.to && t.from < 40 && t.to < 40));
        assert!(trips.windows(2).all(|w| w[0].at_s <= w[1].at_s));
        assert!(trips.iter().all(|t| (55.0..95.0).contains(&t.mass_kg)));
        let down = pattern_trips(Pattern::DownPeak, 3900, 40, 3600.0, 1);
        let outgoing = down.iter().filter(|t| t.to == 0).count() as f64 / down.len() as f64;
        assert!((outgoing - 0.85).abs() < 0.03);
    }

    #[test]
    fn the_day_covers_24_hours_and_peaks_in_the_morning_and_evening() {
        let day = day_profile();
        assert_eq!(day.first().unwrap().start_s, 0.0);
        assert_eq!(day.last().unwrap().end_s, 86_400.0);
        assert!(day.windows(2).all(|w| w[0].end_s == w[1].start_s));
        let trips = generate(&day, 3900, 40, 7);
        let in_hour = |h: f64| {
            trips
                .iter()
                .filter(|t| t.at_s >= h * 3600.0 && t.at_s < (h + 1.0) * 3600.0)
                .count()
        };
        assert!(in_hour(8.0) > 4 * in_hour(11.0) / 2, "morning peak");
        assert!(in_hour(17.0) > in_hour(15.0));
        assert!(in_hour(3.0) < 40);
        // Reproducible.
        assert_eq!(trips, generate(&day, 3900, 40, 7));
    }
}
