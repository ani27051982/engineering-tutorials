//! The README's result tables are built here from the golden files and must
//! appear in the README as they are, so a changed number cannot stay behind.
//!
//! Author: Animesh Kumar Dubey

use crate::golden_files::{golden, list, num};
use serde_json::Value;

const README: &str = include_str!("../../README.md");

fn table(columns: &[&str], rows: Vec<Vec<String>>) -> String {
    let line = |cells: Vec<String>| format!("| {} |\n", cells.join(" | "));
    let head = line(columns.iter().map(|c| c.to_string()).collect());
    let rule = format!("|{}\n", "---|".repeat(columns.len()));
    head + &rule + &rows.into_iter().map(line).collect::<String>()
}

fn text(v: &Value) -> String {
    v.as_str().expect("text").to_string()
}

fn percent(v: &Value) -> String {
    format!("{:.2}%", num(v))
}

/// `12345` as `12,345`.
fn whole(v: &Value) -> String {
    let digits = v.as_u64().expect("a whole number").to_string();
    let mut out = String::new();
    for (i, d) in digits.chars().enumerate() {
        if i > 0 && (digits.len() - i) % 3 == 0 {
            out.push(',');
        }
        out.push(d);
    }
    out
}

/// The five policies as column names.
const POLICIES: [&str; 5] = ["lru", "w-tinylfu", "sieve", "s3-fifo", "gdsf"];

fn by_policy(first: &str) -> Vec<&str> {
    [&[first], &POLICIES[..]].concat()
}

fn steps() -> String {
    let g = golden("step_by_step");
    let p = list(&g["policies"]);
    let reads = text(&g["reads"]);
    let cell = |policy: usize, i: usize| {
        let s = &p[policy]["steps"][i];
        let q = &s["queues"];
        let queue = |name: &str| match text(&q[name]) {
            e if e.is_empty() => "-".to_string(),
            items => items,
        };
        let mut out = match policy {
            2 => format!(
                "{} / {} / {}",
                queue("small"),
                queue("main"),
                queue("ghost")
            ),
            _ => queue("queue"),
        };
        if let Some(hand) = s["hand"].as_str() {
            out += &format!(", hand {hand}");
        }
        match (s["hit"] == true, text(&s["evicted"])) {
            (true, _) => out + " (hit)",
            (false, gone) if gone.is_empty() => out,
            (false, gone) => out + &format!(" ({gone} out)"),
        }
    };
    let rows = reads.chars().enumerate();
    table(
        &["read", "LRU", "SIEVE", "S3-FIFO: small / main / ghost"],
        rows.map(|(i, r)| vec![r.to_string(), cell(0, i), cell(1, i), cell(2, i)])
            .collect(),
    )
}

fn one_hit() -> String {
    let g = golden("one_hit_items");
    let row = |r: &Value| {
        vec![
            text(&r["policy"]),
            percent(&r["hit_pct"]),
            format!("{:.1}%", num(&r["cache_held_by_one_offs_pct"])),
            format!("{} reads", whole(&r["mean_stay_reads"])),
        ]
    };
    table(
        &[
            "policy",
            "hit ratio",
            "cache held by one-off items",
            "mean stay of one",
        ],
        list(&g["policies"]).iter().map(row).collect(),
    )
}

fn value(rows: &Value) -> String {
    let row = |r: &Value| {
        vec![
            text(&r["policy"]),
            percent(&r["hit_pct"]),
            percent(&r["byte_hit_pct"]),
            percent(&r["db_time_saved_pct"]),
            format!("{:.1} min", num(&r["db_minutes_spent"])),
        ]
    };
    table(
        &[
            "policy",
            "hit ratio",
            "byte hit ratio",
            "database time saved",
            "database time spent",
        ],
        list(rows).iter().map(row).collect(),
    )
}

/// Example 3 by hand: one place, a 2 ms item and a 2 s item.
fn by_hand() -> String {
    let g = golden("value_of_a_hit");
    let rows = list(&g["by_hand"]).iter().zip(["2 ms", "2 s"]);
    let row = |(r, kept): (&Value, &str)| {
        vec![
            format!("the {kept} item"),
            format!("{} of {}", r["hits"], r["reads"]),
            format!("{} ms", whole(&r["db_ms_spent"])),
            percent(&r["db_time_saved_pct"]),
        ]
    };
    table(
        &["the cache keeps", "hits", "database time spent", "saved"],
        rows.map(row).collect(),
    )
}

fn favourites() -> String {
    let g = golden("size_and_inflation");
    let row = |r: &Value| {
        let mut cells = vec![text(&r["gdsf"])];
        cells.extend(list(&r["hit_pct_per_phase"]).iter().map(percent));
        cells
    };
    table(
        &[
            "GDSF", "phase 1", "phase 2", "phase 3", "phase 4", "phase 5",
        ],
        list(&g["stale_favourites"]["runs"])
            .iter()
            .map(row)
            .collect(),
    )
}

fn flash() -> String {
    let g = golden("flash_tier");
    let shown = list(&g["runs"]).iter().filter(|r| r["policy"] != "lru");
    let row = |r: &Value| {
        let budget = if r["budget"] == true { " + budget" } else { "" };
        vec![
            text(&r["policy"]),
            text(&r["rule"]) + budget,
            format!("{} MB", whole(&r["written_mb"])),
            format!("{:.2}", num(&r["drive_writes_per_day"])),
            percent(&r["hit_pct"]),
            percent(&r["byte_hit_pct"]),
            percent(&r["db_time_saved_pct"]),
        ]
    };
    table(
        &[
            "memory policy",
            "rule",
            "written",
            "drive writes per day",
            "hit ratio",
            "byte hit ratio",
            "database time saved",
        ],
        shown.map(row).collect(),
    )
}

fn recovery(runs: &Value, name: &str, first: &str) -> String {
    let cell = |p: &Value| {
        let back = match p["reads_to_recover"].is_null() {
            true => "not in 60,000".to_string(),
            false => whole(&p["reads_to_recover"]),
        };
        format!("{back} (-{:.1})", num(&p["worst_drop_pts"]))
    };
    let row = |r: &Value| {
        let mut cells = vec![text(&r[name])];
        cells.extend(list(&r["policies"]).iter().map(cell));
        cells
    };
    table(&by_policy(first), list(runs).iter().map(row).collect())
}

/// One number per workload (rows) and policy (columns) at one memory size.
fn matrix(share: u64, show: impl Fn(&Value) -> String) -> String {
    let g = golden("loadtest");
    let mut cells = list(&g["cells"]).to_vec();
    cells.retain(|c| c["memory_pct_of_catalogue"] == share);
    let rows = cells.chunks(POLICIES.len()).map(|row| {
        let mut out = vec![text(&row[0]["workload"])];
        out.extend(row.iter().map(&show));
        out
    });
    table(&by_policy("workload"), rows.collect())
}

fn work_per_hit() -> String {
    let g = golden("loadtest");
    let mut cells = list(&g["cells"]).to_vec();
    cells.retain(|c| c["memory_pct_of_catalogue"] == 10 && c["workload"] == "zipf");
    let row = |(name, key): (&str, &str)| {
        let mut out = vec![name.to_string()];
        out.extend(cells.iter().map(|c| format!("{:.2}", num(&c[key]))));
        out
    };
    let rows = [
        (
            "exclusive locks per 100 hits",
            "exclusive_locks_per_100_hits",
        ),
        ("counter writes per 100 hits", "counter_writes_per_100_hits"),
        (
            "queue steps per 100 evictions",
            "search_steps_per_100_evictions",
        ),
    ];
    table(&by_policy("counted"), rows.map(row).to_vec())
}

fn leftovers() -> String {
    let g = golden("failure");
    let row = |r: &Value| {
        let mut cells = vec![text(&r["policy"])];
        cells.extend(list(&r["old_favourites_in_memory"]).iter().map(whole));
        cells
    };
    table(
        &[
            "old favourites in memory after",
            "10,000 reads",
            "20,000",
            "30,000",
            "40,000",
        ],
        list(&g["popularity_shift"]["policies"])
            .iter()
            .map(row)
            .collect(),
    )
}

#[test]
fn readme_tables_match_the_golden_files() {
    let (value_g, size_g) = (golden("value_of_a_hit"), golden("size_and_inflation"));
    let failure = golden("failure");
    let tables = [
        ("steps", steps()),
        ("one_hit", one_hit()),
        ("by_hand", by_hand()),
        ("value", value(&value_g["policies"])),
        ("cost_models", value(&size_g["what_to_optimise"])),
        ("favourites", favourites()),
        ("flash", flash()),
        ("scans", recovery(&failure["scans"]["runs"], "scan", "scan")),
        (
            "flash_loss",
            recovery(&failure["flash_loss"]["runs"], "rule", "admission rule"),
        ),
        ("hits_10", matrix(10, |c| percent(&c["hit_pct"]))),
        ("hits_1", matrix(1, |c| percent(&c["hit_pct"]))),
        (
            "with_flash",
            matrix(10, |c| {
                let mb = whole(&c["flash_written_mb"]);
                format!("{}, {mb} MB", percent(&c["with_flash_hit_pct"]))
            }),
        ),
        ("work_per_hit", work_per_hit()),
        ("leftovers", leftovers()),
    ];
    let missing = tables.iter().filter(|(_, t)| !README.contains(t.as_str()));
    let missing: String = missing.map(|(name, t)| format!("== {name}\n{t}")).collect();
    assert!(
        missing.is_empty(),
        "not in the README as built from the golden files:\n{missing}"
    );
}

/// A link to a file of this lesson, or to another lesson, must exist.
#[test]
fn readme_links_to_files_that_exist() {
    // Lessons of this section that are added together with this one.
    let siblings = [
        "../change-log-invalidation/",
        "../query-result-caching/",
        "../cross-region-cache/",
        "../cache-consistency-checker/",
    ];
    let root = std::path::Path::new(env!("CARGO_MANIFEST_DIR"));
    let targets = README
        .split("](")
        .skip(1)
        .filter_map(|s| s.split(')').next());
    let local = targets.filter(|t| !t.starts_with("http") && !t.starts_with('#'));
    let mut checked = 0;
    for target in local.filter(|t| !siblings.contains(t)) {
        assert!(root.join(target).exists(), "{target} does not exist");
        checked += 1;
    }
    assert!(checked > 20, "only {checked} links found");
}
