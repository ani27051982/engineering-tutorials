//! # Iterator
//!
//! Walk a collection without knowing how it is stored.
//!
//! * [`ItemIterator`] is the interface: [`has_next`](ItemIterator::has_next)
//!   never advances, [`next_item`](ItemIterator::next_item) returns the next
//!   element or [`IteratorError::Exhausted`].
//! * [`ForwardIterator`] and [`ReverseIterator`] walk any slice (copied when
//!   they are created).
//! * [`FilterIterator`] wraps another iterator and yields only matches.
//! * [`Playlist`] is the aggregate: it hands out iterators, never its `Vec`.
//! * [`PaginatedIterator`] walks a [`PageSource`] ([`PagedSongApi`] is a fake
//!   paged web API), fetching a page only when it needs the next song.
//!
//! Rust note: the standard library's `Iterator` trait *is* this pattern, with
//! one method `next() -> Option<T>` instead of `has_next` + `next`. This
//! lesson spells out the classic two-method form so it reads like the other
//! five languages; the method is `next_item` so it never clashes with
//! `Iterator::next`. [`into_std`] adapts any of these iterators to the std
//! trait, so `for` loops and adapters such as `map` still work.
//!
//! Behaviour matches `designpatterns/fixtures/regression/iterator.json`.
//!
//! ```
//! use designpatterns::behavioral::iterator::{ItemIterator, Playlist};
//! let mut playlist = Playlist::new();
//! playlist.add("Blue Train", "jazz");
//! playlist.add("Paranoid", "rock");
//! let mut rock = playlist.genre_iterator("rock");
//! assert!(rock.has_next());
//! assert_eq!(rock.next_item().unwrap().title, "Paranoid");
//! assert!(rock.next_item().is_err());
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// Why an iterator or the paged API refused a call.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum IteratorError {
    /// `next_item` was called with no element left. The iterator is unchanged.
    Exhausted,
    /// [`PagedSongApi::new`] was given a page size below 1.
    InvalidPageSize(usize),
}

impl fmt::Display for IteratorError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            IteratorError::Exhausted => write!(f, "iterator is exhausted"),
            IteratorError::InvalidPageSize(k) => write!(f, "page size must be at least 1: {k}"),
        }
    }
}

impl std::error::Error for IteratorError {}

/// The iterator interface of the pattern.
///
/// Both methods take `&mut self` because answering `has_next` may need work
/// (a filter looks ahead, a paged iterator fetches), but that work must never
/// move the position: calling `has_next` any number of times returns the same
/// answer and skips nothing.
pub trait ItemIterator<T> {
    /// Whether [`next_item`](ItemIterator::next_item) would return an element.
    fn has_next(&mut self) -> bool;

    /// Returns the next element and advances.
    ///
    /// # Errors
    /// [`IteratorError::Exhausted`] when no element is left.
    fn next_item(&mut self) -> Result<T, IteratorError>;
}

/// Drains `it` into a `Vec` (calls `next_item` until `has_next` is false).
pub fn collect<T>(it: &mut dyn ItemIterator<T>) -> Vec<T> {
    let mut out = Vec::new();
    while it.has_next() {
        match it.next_item() {
            Ok(v) => out.push(v),
            Err(_) => break, // an iterator that lies about has_next ends the walk
        }
    }
    out
}

/// Adapts one of this module's iterators to `std::iter::Iterator`.
pub fn into_std<T, I: ItemIterator<T>>(it: I) -> StdAdapter<T, I> {
    StdAdapter {
        inner: it,
        _item: std::marker::PhantomData,
    }
}

/// The value returned by [`into_std`].
#[derive(Debug)]
pub struct StdAdapter<T, I> {
    inner: I,
    _item: std::marker::PhantomData<fn() -> T>,
}

impl<T, I: ItemIterator<T>> Iterator for StdAdapter<T, I> {
    type Item = T;

    fn next(&mut self) -> Option<T> {
        self.inner.next_item().ok()
    }
}

impl<T> ItemIterator<T> for Box<dyn ItemIterator<T>> {
    fn has_next(&mut self) -> bool {
        (**self).has_next()
    }

    fn next_item(&mut self) -> Result<T, IteratorError> {
        (**self).next_item()
    }
}

/// Walks a list from first to last.
#[derive(Debug, Clone)]
pub struct ForwardIterator<T> {
    items: Vec<T>,
    pos: usize, // index of the next element
}

impl<T: Clone> ForwardIterator<T> {
    /// Copies `items`, so later changes to the source do not leak in.
    pub fn new(items: &[T]) -> Self {
        ForwardIterator {
            items: items.to_vec(),
            pos: 0,
        }
    }
}

impl<T: Clone> ItemIterator<T> for ForwardIterator<T> {
    fn has_next(&mut self) -> bool {
        self.pos < self.items.len()
    }

    fn next_item(&mut self) -> Result<T, IteratorError> {
        let item = self
            .items
            .get(self.pos)
            .cloned()
            .ok_or(IteratorError::Exhausted)?;
        self.pos += 1;
        Ok(item)
    }
}

/// Walks a list from last to first.
#[derive(Debug, Clone)]
pub struct ReverseIterator<T> {
    items: Vec<T>,
    // How many elements are left. Counting down to 0 avoids the classic
    // off-by-one of a signed index that must stop at -1 (and usize has no -1).
    remaining: usize,
}

impl<T: Clone> ReverseIterator<T> {
    /// Copies `items` and starts at the last one.
    pub fn new(items: &[T]) -> Self {
        ReverseIterator {
            items: items.to_vec(),
            remaining: items.len(),
        }
    }
}

impl<T: Clone> ItemIterator<T> for ReverseIterator<T> {
    fn has_next(&mut self) -> bool {
        self.remaining > 0
    }

    fn next_item(&mut self) -> Result<T, IteratorError> {
        if self.remaining == 0 {
            return Err(IteratorError::Exhausted);
        }
        self.remaining -= 1;
        Ok(self.items[self.remaining].clone())
    }
}

/// Yields the elements of a source iterator that match a predicate.
///
/// To answer `has_next` it must find the next match, so it pulls from the
/// source and keeps that one element buffered until `next_item` returns it.
/// Without the buffer, `has_next` would swallow a match.
pub struct FilterIterator<T> {
    source: Box<dyn ItemIterator<T>>,
    keep: Box<dyn FnMut(&T) -> bool>,
    buffered: Option<T>,
}

impl<T> FilterIterator<T> {
    /// Wraps `source`; `keep` decides which elements pass.
    pub fn new(
        source: impl ItemIterator<T> + 'static,
        keep: impl FnMut(&T) -> bool + 'static,
    ) -> Self {
        FilterIterator {
            source: Box::new(source),
            keep: Box::new(keep),
            buffered: None,
        }
    }
}

impl<T> fmt::Debug for FilterIterator<T> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("FilterIterator")
            .field("has_buffered", &self.buffered.is_some())
            .finish_non_exhaustive()
    }
}

impl<T> ItemIterator<T> for FilterIterator<T> {
    fn has_next(&mut self) -> bool {
        while self.buffered.is_none() && self.source.has_next() {
            match self.source.next_item() {
                Ok(candidate) if (self.keep)(&candidate) => self.buffered = Some(candidate),
                Ok(_) => {}
                Err(_) => return false,
            }
        }
        self.buffered.is_some()
    }

    fn next_item(&mut self) -> Result<T, IteratorError> {
        if !self.has_next() {
            return Err(IteratorError::Exhausted);
        }
        // has_next just filled the buffer, so take() returns Some.
        self.buffered.take().ok_or(IteratorError::Exhausted)
    }
}

/// One playlist entry.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Song {
    /// The song's title.
    pub title: String,
    /// The song's genre, e.g. `"jazz"`.
    pub genre: String,
}

impl Song {
    /// A song with this title and genre.
    pub fn new(title: &str, genre: &str) -> Self {
        Song {
            title: title.to_string(),
            genre: genre.to_string(),
        }
    }
}

/// The aggregate: owns the songs and creates iterators over them. Every
/// iterator works on a copy taken when it is created, so adding a song later
/// does not change an iterator that is already running.
#[derive(Debug, Clone, Default)]
pub struct Playlist {
    songs: Vec<Song>,
}

impl Playlist {
    /// An empty playlist.
    pub fn new() -> Self {
        Self::default()
    }

    /// Appends a song and returns a copy of it.
    pub fn add(&mut self, title: &str, genre: &str) -> Song {
        let song = Song::new(title, genre);
        self.songs.push(song.clone());
        song
    }

    /// Number of songs.
    pub fn size(&self) -> usize {
        self.songs.len()
    }

    /// A copy of the songs, for building other sources such as [`PagedSongApi`].
    pub fn songs(&self) -> Vec<Song> {
        self.songs.clone()
    }

    /// Songs in insertion order.
    pub fn iterator(&self) -> ForwardIterator<Song> {
        ForwardIterator::new(&self.songs)
    }

    /// Songs from last to first.
    pub fn reverse_iterator(&self) -> ReverseIterator<Song> {
        ReverseIterator::new(&self.songs)
    }

    /// Songs of one genre, in insertion order.
    pub fn genre_iterator(&self, genre: &str) -> FilterIterator<Song> {
        let genre = genre.to_string();
        FilterIterator::new(self.iterator(), move |s: &Song| s.genre == genre)
    }
}

/// One page returned by a paged source.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SongPage {
    /// The songs on this page.
    pub items: Vec<Song>,
    /// Whether a later page exists.
    pub has_more: bool,
}

/// Anything that serves songs page by page.
pub trait PageSource {
    /// Returns page `index` (0-based).
    fn fetch_page(&mut self, index: usize) -> SongPage;
}

/// A fake paged web API. [`fetch_count`](PagedSongApi::fetch_count) counts
/// calls, which is how the tests prove that [`PaginatedIterator`] is lazy.
#[derive(Debug, Clone)]
pub struct PagedSongApi {
    songs: Vec<Song>,
    page_size: usize,
    fetches: usize,
}

impl PagedSongApi {
    /// Serves `songs` in pages of `page_size`.
    ///
    /// # Errors
    /// [`IteratorError::InvalidPageSize`] if `page_size` is 0.
    pub fn new(songs: &[Song], page_size: usize) -> Result<Self, IteratorError> {
        if page_size < 1 {
            return Err(IteratorError::InvalidPageSize(page_size));
        }
        Ok(PagedSongApi {
            songs: songs.to_vec(),
            page_size,
            fetches: 0,
        })
    }

    /// How many pages were fetched so far.
    pub fn fetch_count(&self) -> usize {
        self.fetches
    }
}

impl PageSource for PagedSongApi {
    /// Returns songs `[index*k, (index+1)*k)`; each call is one "round trip".
    fn fetch_page(&mut self, index: usize) -> SongPage {
        self.fetches += 1;
        let start = index.saturating_mul(self.page_size).min(self.songs.len());
        let end = start.saturating_add(self.page_size).min(self.songs.len());
        SongPage {
            items: self.songs[start..end].to_vec(),
            has_more: (index + 1).saturating_mul(self.page_size) < self.songs.len(),
        }
    }
}

/// Walks every song of a [`PageSource`]. Nothing is fetched on creation; a
/// page is fetched only when a song that is not loaded yet is needed, and
/// never after a page said `has_more == false`.
#[derive(Debug)]
pub struct PaginatedIterator<S> {
    source: S,
    page: Vec<Song>,
    pos: usize, // index into `page`
    next_page: usize,
    has_more: bool,
}

impl<S: PageSource> PaginatedIterator<S> {
    /// Iterates over `source` lazily. The iterator owns the source; use
    /// [`source`](PaginatedIterator::source) to look at it (e.g. its fetch count).
    pub fn new(source: S) -> Self {
        PaginatedIterator {
            source,
            page: Vec::new(),
            pos: 0,
            next_page: 0,
            has_more: true,
        }
    }

    /// The wrapped source.
    pub fn source(&self) -> &S {
        &self.source
    }

    fn ensure_loaded(&mut self) {
        // while, not if: an empty page that still says has_more must not end the walk.
        while self.pos >= self.page.len() && self.has_more {
            let page = self.source.fetch_page(self.next_page);
            self.next_page += 1;
            self.page = page.items;
            self.pos = 0;
            self.has_more = page.has_more;
        }
    }
}

impl<S: PageSource> ItemIterator<Song> for PaginatedIterator<S> {
    fn has_next(&mut self) -> bool {
        self.ensure_loaded();
        self.pos < self.page.len()
    }

    fn next_item(&mut self) -> Result<Song, IteratorError> {
        if !self.has_next() {
            return Err(IteratorError::Exhausted);
        }
        let song = self.page[self.pos].clone();
        self.pos += 1;
        Ok(song)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn titles(it: &mut dyn ItemIterator<Song>) -> Vec<String> {
        collect(it).into_iter().map(|s| s.title).collect()
    }

    fn mixed() -> Playlist {
        let mut p = Playlist::new();
        p.add("Blue Train", "jazz");
        p.add("Paranoid", "rock");
        p.add("So What", "jazz");
        p.add("Back in Black", "rock");
        p
    }

    fn songs(n: usize) -> Vec<Song> {
        (1..=n)
            .map(|i| Song::new(&format!("Track {i}"), "pop"))
            .collect()
    }

    #[test]
    fn forward_and_reverse_visit_every_song() {
        let p = mixed();
        assert_eq!(p.size(), 4);
        assert_eq!(
            titles(&mut p.iterator()),
            ["Blue Train", "Paranoid", "So What", "Back in Black"]
        );
        assert_eq!(
            titles(&mut p.reverse_iterator()),
            ["Back in Black", "So What", "Paranoid", "Blue Train"]
        );
    }

    #[test]
    fn next_on_exhausted_iterator_is_an_error_and_changes_nothing() {
        let mut it = ForwardIterator::new(&[1]);
        assert_eq!(it.next_item(), Ok(1));
        assert_eq!(it.next_item(), Err(IteratorError::Exhausted));
        assert_eq!(it.next_item(), Err(IteratorError::Exhausted));
        assert!(!it.has_next());
        let mut rev = ReverseIterator::<i32>::new(&[]);
        assert!(!rev.has_next());
        assert_eq!(rev.next_item(), Err(IteratorError::Exhausted));
        assert_eq!(
            IteratorError::Exhausted.to_string(),
            "iterator is exhausted"
        );
    }

    #[test]
    fn has_next_never_advances() {
        let mut it = mixed().genre_iterator("rock");
        for _ in 0..3 {
            assert!(it.has_next());
        }
        assert_eq!(it.next_item().unwrap().title, "Paranoid");
        assert!(it.has_next());
        assert!(it.has_next());
        assert_eq!(it.next_item().unwrap().title, "Back in Black");
        assert!(!it.has_next());
        assert_eq!(it.next_item(), Err(IteratorError::Exhausted));
    }

    #[test]
    fn filter_with_no_match_is_empty() {
        let mut it = mixed().genre_iterator("classical");
        assert!(!it.has_next());
        assert!(it.next_item().is_err());
    }

    #[test]
    fn filter_wraps_any_iterator() {
        let mut evens_backwards =
            FilterIterator::new(ReverseIterator::new(&[1, 2, 3, 4]), |n| n % 2 == 0);
        assert_eq!(collect(&mut evens_backwards), [4, 2]);
    }

    #[test]
    fn iterators_work_on_a_snapshot() {
        let mut p = mixed();
        let mut it = p.iterator();
        p.add("Late Arrival", "rock");
        assert_eq!(titles(&mut it).len(), 4);
        assert_eq!(p.size(), 5);
    }

    #[test]
    fn paged_api_validates_page_size_and_serves_slices() {
        assert_eq!(
            PagedSongApi::new(&songs(3), 0).unwrap_err(),
            IteratorError::InvalidPageSize(0)
        );
        let mut api = PagedSongApi::new(&songs(5), 2).unwrap();
        let page = api.fetch_page(2);
        assert_eq!(page.items, vec![Song::new("Track 5", "pop")]);
        assert!(!page.has_more);
        assert!(api.fetch_page(0).has_more);
        assert!(api.fetch_page(9).items.is_empty());
        assert_eq!(api.fetch_count(), 3);
    }

    #[test]
    fn paginated_iterator_is_lazy() {
        let mut it = PaginatedIterator::new(PagedSongApi::new(&songs(5), 2).unwrap());
        assert_eq!(it.source().fetch_count(), 0, "nothing fetched on creation");
        assert!(it.has_next());
        assert_eq!(it.source().fetch_count(), 1);
        it.next_item().unwrap();
        it.next_item().unwrap();
        assert_eq!(it.source().fetch_count(), 1, "page 2 not needed yet");
        assert!(it.has_next());
        assert_eq!(it.source().fetch_count(), 2);
        assert_eq!(collect(&mut it).len(), 3);
        assert_eq!(it.source().fetch_count(), 3);
        assert!(it.next_item().is_err());
        assert_eq!(
            it.source().fetch_count(),
            3,
            "never fetches past has_more = false"
        );
    }

    #[test]
    fn paginated_iterator_over_exact_pages_and_empty_api() {
        let mut four = PaginatedIterator::new(PagedSongApi::new(&songs(4), 2).unwrap());
        assert_eq!(collect(&mut four).len(), 4);
        assert_eq!(four.source().fetch_count(), 2);
        let mut empty = PaginatedIterator::new(PagedSongApi::new(&[], 3).unwrap());
        assert!(!empty.has_next());
        assert!(!empty.has_next());
        assert_eq!(empty.source().fetch_count(), 1);
    }

    #[test]
    fn paginated_iterator_skips_empty_pages_that_say_has_more() {
        // A source whose first page is empty but promises more.
        struct Gappy {
            calls: usize,
        }
        impl PageSource for Gappy {
            fn fetch_page(&mut self, index: usize) -> SongPage {
                self.calls += 1;
                match index {
                    0 => SongPage {
                        items: vec![],
                        has_more: true,
                    },
                    _ => SongPage {
                        items: vec![Song::new("Found", "pop")],
                        has_more: false,
                    },
                }
            }
        }
        let mut it = PaginatedIterator::new(Gappy { calls: 0 });
        assert_eq!(titles(&mut it), ["Found"]);
        assert_eq!(it.source().calls, 2);
    }

    #[test]
    fn std_adapter_and_boxed_iterators() {
        let doubled: Vec<i32> = into_std(ForwardIterator::new(&[1, 2, 3]))
            .map(|n| n * 2)
            .collect();
        assert_eq!(doubled, [2, 4, 6]);
        let mut boxed: Box<dyn ItemIterator<Song>> = Box::new(mixed().reverse_iterator());
        assert!(boxed.has_next());
        assert_eq!(boxed.next_item().unwrap().title, "Back in Black");
        assert!(format!("{:?}", mixed().genre_iterator("rock")).starts_with("FilterIterator"));
    }
}
