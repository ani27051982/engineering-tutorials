//! A seeded random search for lost writes.
//!
//! Many short histories of puts and deletes with fresh, old or no contexts,
//! through any coordinator, while nodes stop, crash, lose their disk, join,
//! leave, hand off hints and purge tombstones. The test keeps its own record
//! of what every client had read, without looking inside a clock, and after
//! everything has been repaired it asks of each acknowledged write: is it
//! there, or does something that is there (or a purged delete) come from a
//! client that had read it? The other way round, nothing that an
//! acknowledged write replaced may be back.
//!
//! Between two full repairs at most one node forgets data, because that is
//! all that W = 2 promises to survive.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{Seeded, NODES};
use kvstore::cluster::{Cluster, Config, Consistency, KvError};
use kvstore::engine::EngineConfig;
use kvstore::vclock::VClock;
use std::collections::{BTreeMap, BTreeSet};

const KEYS: [&str; 3] = ["cart", "user", "stock"];
const GRACE_MS: u64 = 1_000;

type Ids = BTreeSet<usize>;

/// One write the test sent, acknowledged or not.
struct Sent {
    key: usize,
    acked: bool,
    delete: bool,
    /// Writes its author had read, directly or through others.
    over: Ids,
}

struct Search {
    c: Cluster,
    rng: Seeded,
    sent: Vec<Sent>,
    /// (key, clock text) of every version -> index in `sent`.
    ids: BTreeMap<(usize, String), usize>,
    /// Contexts clients still have, per key, with the writes they stand for.
    contexts: Vec<Vec<(VClock, Ids)>>,
    purged: bool,
    may_forget: bool,
}

impl Search {
    fn new(seed: u64) -> Self {
        let mut rng = Seeded::new(seed);
        let cfg = Config {
            read_repair: rng.below(2) == 0,
            storage: EngineConfig {
                gc_grace_ms: GRACE_MS,
                memtable_bytes: if rng.below(2) == 0 { 200 } else { 4_096 },
                ..EngineConfig::default()
            },
            ..Config::default()
        };
        Search {
            c: Cluster::new(cfg, &NODES).unwrap(),
            rng,
            sent: Vec::new(),
            ids: BTreeMap::new(),
            contexts: vec![Vec::new(); KEYS.len()],
            purged: false,
            may_forget: true,
        }
    }

    /// The writes behind these versions and everything those had read.
    fn known(&self, k: usize, clocks: impl IntoIterator<Item = VClock>) -> Ids {
        let mut out = Ids::new();
        for c in clocks {
            let id = self.ids[&(k, c.to_string())];
            out.insert(id);
            out.extend(&self.sent[id].over);
        }
        out
    }

    fn write(&mut self, k: usize, delete: bool) {
        // One in four writes comes without a context, the others with one of
        // the last six that some client got, so often with an old one.
        let n = self.contexts[k].len();
        let (context, mut over) = if n == 0 || self.rng.below(4) == 0 {
            (VClock::new(), Ids::new())
        } else {
            self.contexts[k][n - 1 - self.rng.below(n.min(6) as u64) as usize].clone()
        };
        let via = self.c.preference_list(KEYS[k])[self.rng.below(3) as usize].clone();
        let id = self.sent.len();
        let text = id.to_string();
        let value = (!delete).then_some(text.as_str());
        let version = match self.c.prepare_write(&via, KEYS[k], value, &context) {
            Ok(p) => p.version,
            Err(KvError::NodeDown(_) | KvError::TooManySiblings(_)) => return,
            Err(e) => panic!("an honest context {context} was refused: {e}"),
        };
        if context.is_empty() {
            // See `prepare_write`: a delete takes what the coordinator
            // holds, a put only finished deletes.
            let held = self.c.node(&via).unwrap().versions(KEYS[k]);
            let held = held.into_iter().filter(|v| delete || v.value.is_none());
            over = self.known(k, held.map(|v| v.clock));
        }
        let twin = self.ids.insert((k, version.clock.to_string()), id);
        assert_eq!(twin, None, "clock {} given out twice", version.clock);
        let done = match value {
            Some(v) => self.c.put_via(&via, KEYS[k], v, &context),
            None => self.c.delete_via(&via, KEYS[k], &context),
        };
        if done.is_ok() {
            let mut seen = over.clone();
            seen.insert(id);
            self.contexts[k].push((version.clock, seen));
        }
        self.sent.push(Sent {
            key: k,
            acked: done.is_ok(),
            delete,
            over,
        });
    }

    fn read(&mut self, k: usize) {
        if let Ok(r) = self.c.get(KEYS[k]) {
            let seen = self.known(k, r.versions.into_iter().map(|v| v.clock));
            self.contexts[k].push((r.context, seen));
        }
    }

    fn names(&self) -> Vec<String> {
        self.c.nodes().map(|n| n.name().to_string()).collect()
    }

    fn repair_and_check(&mut self) {
        for n in self.names() {
            self.c.recover(&n).unwrap();
        }
        self.c.handoff();
        self.c.anti_entropy_all();
        self.c.anti_entropy_all();
        self.may_forget = true;
        for (k, key) in KEYS.iter().enumerate() {
            let there: Ids = self
                .c
                .get_at(key, Consistency::All)
                .unwrap()
                .versions
                .iter()
                .map(|v| self.ids[&(k, v.clock.to_string())])
                .collect();
            let mut explained: Ids = there.clone();
            explained.extend(there.iter().flat_map(|&i| &self.sent[i].over));
            for (id, w) in self.sent.iter().enumerate() {
                if self.purged && w.key == k && w.delete {
                    explained.insert(id);
                    explained.extend(&w.over);
                }
            }
            for (id, w) in self.sent.iter().enumerate() {
                if w.key == k && w.acked {
                    assert!(explained.contains(&id), "write {id} lost, there: {there:?}");
                    let back: Vec<_> = w.over.intersection(&there).collect();
                    assert!(back.is_empty(), "{back:?} back, {id} had replaced it");
                }
            }
        }
    }

    fn step(&mut self) {
        let k = self.rng.below(KEYS.len() as u64) as usize;
        let names = self.names();
        let n = names[self.rng.below(names.len() as u64) as usize].clone();
        match self.rng.below(100) {
            0..=41 => self.write(k, false),
            42..=49 => self.write(k, true),
            50..=63 => self.read(k),
            64..=67 => self.c.fail(&n).unwrap(),
            68..=71 => self.c.crash(&n, 0).unwrap(),
            72..=81 => self.c.recover(&n).unwrap(),
            82..=84 if self.may_forget => {
                self.c.wipe(&n).unwrap();
                self.may_forget = false;
            }
            85..=87 => {
                // Also names that were in use before.
                let name = ["f", "g", "a", "b"][self.rng.below(4) as usize];
                let _ = self.c.add_node(name);
            }
            88..=90 => {
                let _ = self.c.remove_node(&n);
            }
            91..=93 => {
                self.c.handoff();
            }
            94..=95 => {
                self.c.anti_entropy_all();
            }
            96..=97 => {
                // Everything is repaired and the grace period is over: some
                // nodes compact, the others still hold the tombstones.
                self.repair_and_check();
                self.purged = true;
                self.c.advance(GRACE_MS);
                for n in self.names() {
                    if self.rng.below(2) == 0 {
                        self.c.compact(&n).unwrap();
                    }
                }
            }
            _ => self.repair_and_check(),
        }
    }
}

#[test]
fn random_failures_never_lose_an_acknowledged_write() {
    let (mut acked, mut concurrent) = (0, 0);
    for seed in 0..60 {
        let mut s = Search::new(seed);
        for _ in 0..80 {
            s.step();
        }
        s.repair_and_check();
        acked += s.sent.iter().filter(|w| w.acked).count();
        concurrent += (0..KEYS.len())
            .filter(|&k| s.c.get(KEYS[k]).unwrap().has_siblings())
            .count();
    }
    // The search is only worth something if much of it succeeds.
    assert!(acked > 1_000, "{acked} acknowledged writes");
    assert!(concurrent > 20, "{concurrent} keys ended with siblings");
}
