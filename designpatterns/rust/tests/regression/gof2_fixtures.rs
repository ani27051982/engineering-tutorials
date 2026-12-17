//! Every case of the four `gof2` fixture files (chainofresponsibility,
//! iterator, mediator, memento), one test per file. The fixture shapes are
//! described in `designpatterns/contracts/gof2.md`.
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::rc::Rc;

use serde_json::{json, Value};

use crate::fixtures::{cases, load, name, str_of};
use designpatterns::behavioral::chainofresponsibility::{
    default_chain, Approver, Director, Manager, TeamLead,
};
use designpatterns::behavioral::iterator::{
    ItemIterator, PagedSongApi, PaginatedIterator, Playlist, Song,
};
use designpatterns::behavioral::mediator::{ChatRoom, User};
use designpatterns::behavioral::memento::{count_from, Editor, History, Snapshot};

fn error() -> Value {
    json!("error")
}

#[test]
fn chainofresponsibility_fixture() {
    let fixture = load("chainofresponsibility");
    // The chain's shape is in the file too; check it first so a changed limit
    // fails here with a clear message instead of in every case.
    assert_eq!(
        fixture["limits"],
        json!({"TeamLead": TeamLead::LIMIT_CENTS, "Manager": Manager::LIMIT_CENTS,
               "Director": Director::LIMIT_CENTS})
    );
    let chain = default_chain();
    let mut order = Vec::new();
    let mut h: Option<&dyn Approver> = Some(chain.as_ref());
    while let Some(handler) = h {
        order.push(handler.name().to_string());
        h = handler.successor();
    }
    assert_eq!(json!(order), fixture["order"]);

    for case in cases(&fixture) {
        let amount = case["inputs"]["amount_cents"].as_i64().unwrap();
        let got = match default_chain().approve(amount) {
            Ok(r) => json!({"approved_by": r.approved_by, "path": r.path}),
            Err(_) => error(),
        };
        assert_eq!(got, case["expected"], "case {:?}", name(case));
    }
}

#[test]
fn iterator_fixture() {
    let fixture = load("iterator");
    for case in cases(&fixture) {
        let songs: Vec<Song> = case["songs"]
            .as_array()
            .unwrap()
            .iter()
            .map(|s| Song::new(str_of(s, "title"), str_of(s, "genre")))
            .collect();
        let mut playlist = Playlist::new();
        for s in &songs {
            playlist.add(&s.title, &s.genre);
        }
        let spec = &case["iterator"];
        // The paged iterator is kept concretely typed so `fetches` can read
        // its API's counter; the others go behind the trait object.
        let mut paged: Option<PaginatedIterator<PagedSongApi>> = None;
        let mut plain: Option<Box<dyn ItemIterator<Song>>> = None;
        match str_of(spec, "kind") {
            "forward" => plain = Some(Box::new(playlist.iterator())),
            "reverse" => plain = Some(Box::new(playlist.reverse_iterator())),
            "genre" => plain = Some(Box::new(playlist.genre_iterator(str_of(spec, "genre")))),
            "paged" => {
                let k = spec["page_size"].as_u64().unwrap() as usize;
                paged = Some(PaginatedIterator::new(
                    PagedSongApi::new(&playlist.songs(), k).unwrap(),
                ));
            }
            other => panic!("unknown iterator kind {other}"),
        }
        let mut results = Vec::new();
        for op in case["ops"].as_array().unwrap() {
            let it: &mut dyn ItemIterator<Song> = match (&mut paged, &mut plain) {
                (Some(p), _) => p,
                (None, Some(b)) => b,
                (None, None) => unreachable!(),
            };
            let value = match op[0].as_str().unwrap() {
                "has_next" => json!(it.has_next()),
                "next" => it.next_item().map_or_else(|_| error(), |s| json!(s.title)),
                "drain" => {
                    let mut rest = Vec::new();
                    while it.has_next() {
                        rest.push(it.next_item().unwrap().title);
                    }
                    json!(rest)
                }
                "fetches" => json!(paged.as_ref().expect("paged only").source().fetch_count()),
                other => panic!("unknown op {other}"),
            };
            results.push(value);
        }
        assert_eq!(json!(results), case["expected"], "case {:?}", name(case));
    }
}

#[test]
fn mediator_fixture() {
    let fixture = load("mediator");
    for case in cases(&fixture) {
        let room = ChatRoom::new();
        let mut users: BTreeMap<String, Rc<User>> = BTreeMap::new();
        let mut user = |n: &str| {
            users
                .entry(n.to_string())
                .or_insert_with(|| User::new(n, &room))
                .clone()
        };
        let mut results = Vec::new();
        for op in case["ops"].as_array().unwrap() {
            let arg = |i: usize| op[i].as_str().unwrap();
            let value = match arg(0) {
                "join" => room
                    .join(&user(arg(1)))
                    .map_or_else(|_| error(), |()| Value::Null),
                "leave" => room
                    .leave(&user(arg(1)))
                    .map_or_else(|_| error(), |()| Value::Null),
                "send" => user(arg(1))
                    .send(arg(2))
                    .map_or_else(|_| error(), |n| json!(n)),
                "send_to" => {
                    // Create the recipient too: the runner tracks every name it sees.
                    user(arg(2));
                    user(arg(1))
                        .send_to(arg(2), arg(3))
                        .map_or_else(|_| error(), |()| Value::Null)
                }
                other => panic!("unknown op {other}"),
            };
            results.push(value);
        }
        let logs: serde_json::Map<String, Value> = users
            .iter()
            .map(|(n, u)| (n.clone(), json!(u.received())))
            .collect();
        assert_eq!(
            json!({"results": results, "logs": logs}),
            case["expected"],
            "case {:?}",
            name(case)
        );
    }
}

#[test]
fn memento_fixture() {
    let fixture = load("memento");
    for case in cases(&fixture) {
        let mut editor = Editor::new();
        let max = case["max_history"].as_u64().unwrap() as usize;
        let mut history: History<Snapshot> = History::new(max).unwrap();
        let mut results = Vec::new();
        for op in case["ops"].as_array().unwrap() {
            let value = match op[0].as_str().unwrap() {
                "type" => {
                    editor.type_text(op[1].as_str().unwrap());
                    Value::Null
                }
                // A negative position cannot even be expressed as usize:
                // that is this runner's check, as the contract says.
                "move" => match usize::try_from(op[1].as_i64().unwrap()) {
                    Ok(p) => editor.move_to(p).map_or_else(|_| error(), |()| Value::Null),
                    Err(_) => error(),
                },
                "backspace" => match count_from(op[1].as_i64().unwrap()) {
                    Ok(n) => {
                        editor.backspace(n);
                        Value::Null
                    }
                    Err(_) => error(),
                },
                "save" => {
                    history.push(editor.save());
                    json!(history.size())
                }
                "undo" => match history.pop() {
                    Ok(s) => editor
                        .restore(&s)
                        .map_or_else(|_| error(), |()| Value::Null),
                    Err(_) => error(),
                },
                "text" => json!(editor.text()),
                "cursor" => json!(editor.cursor()),
                "history_size" => json!(history.size()),
                other => panic!("unknown op {other}"),
            };
            results.push(value);
        }
        assert_eq!(json!(results), case["expected"], "case {:?}", name(case));
    }
}
