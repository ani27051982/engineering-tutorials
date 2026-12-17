//! Named regression tests for the `gof2` patterns. The test name is the bug;
//! the comment says how it would creep back in.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::chainofresponsibility::{default_chain, REJECTED};
use designpatterns::behavioral::iterator::{
    collect, ItemIterator, PagedSongApi, PaginatedIterator, Playlist, ReverseIterator, Song,
};
use designpatterns::behavioral::mediator::{ChatRoom, User};
use designpatterns::behavioral::memento::{Editor, History, MementoError};

/// Bug: `amount < limit` instead of `<=` escalates a claim of exactly the
/// limit to the next level.
#[test]
fn chain_limit_is_inclusive_so_exact_limit_is_not_escalated() {
    let chain = default_chain();
    assert_eq!(chain.approve(100_000).unwrap().approved_by, "TeamLead");
    assert_eq!(chain.approve(500_000).unwrap().approved_by, "Manager");
    assert_eq!(chain.approve(2_000_000).unwrap().approved_by, "Director");
}

/// Bug: the last handler returns an empty result (or panics) instead of an
/// explicit rejection that still lists every handler that was asked.
#[test]
fn chain_rejection_still_reports_every_handler_walked() {
    let r = default_chain().approve(i64::MAX).unwrap();
    assert_eq!(r.approved_by, REJECTED);
    assert_eq!(r.path, ["TeamLead", "Manager", "Director"]);
}

/// Bug: a filter whose `has_next` pulls from the source without buffering
/// the match loses that match.
#[test]
fn filter_has_next_must_not_consume_a_match() {
    let mut p = Playlist::new();
    p.add("A", "rock");
    p.add("B", "jazz");
    p.add("C", "rock");
    let mut it = p.genre_iterator("rock");
    for _ in 0..5 {
        assert!(it.has_next());
    }
    let titles: Vec<String> = collect(&mut it).into_iter().map(|s| s.title).collect();
    assert_eq!(titles, ["A", "C"]);
}

/// Bug: a reverse loop that stops at index 1 (or starts at `len`) skips the
/// first element or reads past the end.
#[test]
fn reverse_iterator_must_include_the_first_element() {
    assert_eq!(collect(&mut ReverseIterator::new(&[1, 2, 3])), [3, 2, 1]);
    assert_eq!(collect(&mut ReverseIterator::new(&[7])), [7]);
}

/// Bug: fetching every page up front, or one page past the last one after
/// `has_more == false`.
#[test]
fn paginated_iterator_must_not_fetch_eagerly_or_past_the_end() {
    let songs: Vec<Song> = (0..4).map(|i| Song::new(&format!("T{i}"), "pop")).collect();
    let mut it = PaginatedIterator::new(PagedSongApi::new(&songs, 2).unwrap());
    assert_eq!(it.source().fetch_count(), 0);
    assert_eq!(collect(&mut it).len(), 4);
    assert!(!it.has_next());
    assert!(it.next_item().is_err());
    assert_eq!(it.source().fetch_count(), 2);
}

/// Bug: broadcasting to every member, sender included.
#[test]
fn broadcast_must_not_echo_to_the_sender() {
    let room = ChatRoom::new();
    let alice = User::new("alice", &room);
    let bob = User::new("bob", &room);
    room.join(&alice).unwrap();
    room.join(&bob).unwrap();
    assert_eq!(alice.send("hi").unwrap(), 1);
    assert!(alice.received().is_empty());
}

/// Bug: a room holding strong references to its users (while users hold the
/// room) forms an `Rc` cycle and leaks every user forever.
#[test]
fn room_must_not_keep_users_alive() {
    let room = ChatRoom::new();
    let bob = User::new("bob", &room);
    room.join(&bob).unwrap();
    let weak = std::rc::Rc::downgrade(&bob);
    drop(bob);
    assert!(weak.upgrade().is_none());
}

/// Bug: a full history that drops the newest snapshot (or refuses the push)
/// instead of the oldest.
#[test]
fn history_overflow_drops_the_oldest_not_the_newest() {
    let mut e = Editor::new();
    let mut h = History::new(2).unwrap();
    for s in ["a", "b", "c"] {
        e.type_text(s);
        h.push(e.save());
    }
    e.restore(&h.pop().unwrap()).unwrap();
    assert_eq!(e.text(), "abc");
    e.restore(&h.pop().unwrap()).unwrap();
    assert_eq!(e.text(), "ab");
    assert_eq!(h.pop().unwrap_err(), MementoError::EmptyHistory);
}

/// Bug: a snapshot that shares the editor's buffer instead of copying it
/// changes whenever the editor does.
#[test]
fn snapshot_must_not_change_when_the_editor_changes() {
    let mut e = Editor::new();
    e.type_text("draft");
    let snap = e.save();
    e.move_to(0).unwrap();
    e.type_text(">> ");
    e.backspace(2);
    e.restore(&snap).unwrap();
    assert_eq!((e.text(), e.cursor()), ("draft", 5));
}
