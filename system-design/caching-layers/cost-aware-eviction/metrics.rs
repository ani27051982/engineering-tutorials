//! Prometheus text, a latency histogram and JSON log lines.
//!
//! The cache keeps its own counters; [`Page`] only writes them down in the
//! text format, so there is one source for each number. A shorter version of
//! the module in the [multi-level cache](../multi-level-cache/) lesson.
//!
//! Author: Animesh Kumar Dubey

use std::fmt::{Display, Write as _};
use std::sync::atomic::{AtomicU64, Ordering};

/// A page in the Prometheus text format, built family by family.
#[derive(Debug, Default)]
pub struct Page {
    text: String,
}

impl Page {
    /// Add a family of one kind (`counter` or `gauge`): `(labels, value)`
    /// per series, with labels written like `source="memory"`.
    pub fn family<V: Display>(
        &mut self,
        name: &str,
        kind: &str,
        help: &str,
        series: &[(String, V)],
    ) -> &mut Self {
        self.head(name, kind, help);
        for (labels, v) in series {
            let _ = writeln!(self.text, "{name}{{{labels}}} {v}");
        }
        self
    }

    /// Add a family with a single series and no labels.
    pub fn single<V: Display>(&mut self, name: &str, kind: &str, help: &str, v: V) -> &mut Self {
        self.head(name, kind, help);
        let _ = writeln!(self.text, "{name} {v}");
        self
    }

    /// Add a latency histogram, in seconds.
    pub fn histogram(&mut self, name: &str, help: &str, h: &Histogram) -> &mut Self {
        self.head(name, "histogram", help);
        let mut total = 0;
        for (i, count) in h.counts.iter().enumerate() {
            total += count.load(Ordering::Relaxed);
            let le = match BOUNDS_US.get(i) {
                Some(b) => (*b as f64 / 1e6).to_string(),
                None => "+Inf".into(),
            };
            let _ = writeln!(self.text, "{name}_bucket{{le=\"{le}\"}} {total}");
        }
        let sum = h.sum_us.load(Ordering::Relaxed) as f64 / 1e6;
        let _ = writeln!(self.text, "{name}_sum {sum}\n{name}_count {total}");
        self
    }

    /// The finished page.
    pub fn finish(&mut self) -> String {
        std::mem::take(&mut self.text)
    }

    fn head(&mut self, name: &str, kind: &str, help: &str) {
        let _ = writeln!(self.text, "# HELP {name} {help}\n# TYPE {name} {kind}");
    }
}

/// Upper bounds of the latency buckets, in microseconds.
const BOUNDS_US: [u64; 13] = [
    50, 100, 200, 500, 1_000, 2_000, 5_000, 10_000, 50_000, 100_000, 500_000, 1_000_000, 5_000_000,
];

/// A latency histogram over fixed buckets.
#[derive(Debug, Default)]
pub struct Histogram {
    counts: [AtomicU64; BOUNDS_US.len() + 1],
    sum_us: AtomicU64,
}

impl Histogram {
    /// Record one duration in microseconds.
    pub fn observe(&self, us: u64) {
        let i = BOUNDS_US.partition_point(|&b| b < us);
        self.counts[i].fetch_add(1, Ordering::Relaxed);
        self.sum_us.fetch_add(us, Ordering::Relaxed);
    }
}

/// The sum of every series of `name` whose labels contain `filter`, read
/// from a page (used by the load test and the tests).
pub fn read_metric(page: &str, name: &str, filter: &str) -> f64 {
    page.lines()
        .filter_map(|l| l.rsplit_once(' '))
        .filter(|(series, _)| {
            let (n, labels) = series.split_once('{').unwrap_or((series, ""));
            n == name && labels.contains(filter)
        })
        .filter_map(|(_, v)| v.parse::<f64>().ok())
        .sum()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn writes_and_reads_the_text_format() {
        let h = Histogram::default();
        for us in [50, 51, 9_000_000] {
            h.observe(us);
        }
        let page = Page::default()
            .family(
                "x_total",
                "counter",
                "Things.",
                &[("a=\"1\"".into(), 3), ("a=\"2\"".into(), 4)],
            )
            .single("y", "gauge", "One.", 1.5)
            .histogram("z_seconds", "Time.", &h)
            .finish();
        assert!(page
            .starts_with("# HELP x_total Things.\n# TYPE x_total counter\nx_total{a=\"1\"} 3\n"));
        assert!(page.contains("# TYPE y gauge\ny 1.5\n"));
        assert!(page.contains("z_seconds_bucket{le=\"0.00005\"} 1\n"));
        assert!(page.contains("z_seconds_bucket{le=\"0.0001\"} 2\n"));
        assert!(page.contains("z_seconds_bucket{le=\"+Inf\"} 3\n"));
        assert!(page.contains("z_seconds_sum 9.000101\nz_seconds_count 3\n"));
        assert_eq!(read_metric(&page, "x_total", "a=\"2\""), 4.0);
        assert_eq!(read_metric(&page, "x_total", ""), 7.0);
        assert_eq!(read_metric(&page, "y", ""), 1.5);
        assert_eq!(read_metric(&page, "x", ""), 0.0);
    }
}
