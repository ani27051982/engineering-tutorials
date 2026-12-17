//! Runnable demo of the Iterator lesson: a `Playlist` is walked forwards,
//! backwards, filtered by genre, and page by page from a fake API.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example behavioral_iterator
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::iterator::{
    collect, into_std, ItemIterator, PagedSongApi, PaginatedIterator, Playlist,
};

/// Shows each iterator over the same playlist, lazy paging, adapting to
/// `std::iter::Iterator`, and the errors for an exhausted iterator and a bad
/// page size.
fn main() {
    println!("== Iterator (Playlist) ==");

    let mut playlist = Playlist::new();
    playlist.add("Blue Train", "jazz");
    playlist.add("Paranoid", "rock");
    playlist.add("So What", "jazz");
    playlist.add("Back in Black", "rock");
    playlist.add("Take Five", "jazz");
    let titles = |songs: Vec<designpatterns::behavioral::iterator::Song>| {
        songs.into_iter().map(|s| s.title).collect::<Vec<_>>()
    };
    println!("playlist size {}", playlist.size());
    println!("forward -> {:?}", titles(collect(&mut playlist.iterator())));
    println!(
        "reverse -> {:?}",
        titles(collect(&mut playlist.reverse_iterator()))
    );
    println!(
        "genre jazz -> {:?}",
        titles(collect(&mut playlist.genre_iterator("jazz")))
    );

    // has_next() never moves the position, however often it is asked.
    let mut it = playlist.genre_iterator("rock");
    println!(
        "rock: has_next() x3 -> {} {} {}",
        it.has_next(),
        it.has_next(),
        it.has_next()
    );

    // The paged iterator fetches a page only when the previous one is used up.
    let api = match PagedSongApi::new(&playlist.songs(), 2) {
        Ok(api) => api,
        Err(e) => {
            println!("PagedSongApi::new -> error: {e}");
            return;
        }
    };
    let mut paged = PaginatedIterator::new(api);
    if let Ok(first) = paged.next_item() {
        println!(
            "paged (page size 2): next_item() -> {:?}, fetches so far {}",
            first.title,
            paged.source().fetch_count()
        );
    }
    let rest = titles(collect(&mut paged));
    println!(
        "paged: rest -> {:?}, fetches {}",
        rest,
        paged.source().fetch_count()
    );

    // Adapter to the standard library's Iterator, so for loops and adapters work.
    let upper: Vec<String> = into_std(playlist.iterator())
        .map(|s| s.title.to_uppercase())
        .take(2)
        .collect();
    println!("into_std(iterator()).map(upper).take(2) -> {upper:?}");

    // Error paths.
    let mut done = playlist.genre_iterator("blues");
    match done.next_item() {
        Ok(s) => println!("genre blues next_item() -> unexpected {}", s.title),
        Err(e) => println!("genre blues next_item() -> error: {e}"),
    }
    match PagedSongApi::new(&playlist.songs(), 0) {
        Ok(_) => println!("PagedSongApi::new(page size 0) -> unexpected ok"),
        Err(e) => println!("PagedSongApi::new(page size 0) -> error: {e}"),
    }
}
