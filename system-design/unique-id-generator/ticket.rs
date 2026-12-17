//! Ticket servers and segment allocation: IDs from a central counter,
//! made fast and available.
//!
//! **Flickr's ticket servers** (described on Flickr's engineering blog in
//! 2010) are MySQL databases whose only job is an auto-increment counter.
//! To avoid a single point of failure there are two, configured so one
//! hands out odd numbers and the other even numbers
//! (`auto-increment-increment = 2`, offsets 1 and 2). Clients alternate
//! between them and use the other when one is down. IDs are unique and
//! short (64-bit, dense), but only *roughly* ordered across the two servers.
//!
//! [`TicketServer`] is one such counter: it hands out `offset`,
//! `offset + increment`, `offset + 2 x increment`, ...
//! [`TicketPair`] is the two of them with round robin and failover.
//!
//! **Segment allocation** removes the database round trip from every ID. A
//! client takes a whole range (a *segment*) of, say, 1,000 tickets in one
//! request (`UPDATE ... SET max_id = max_id + step`) and hands them out from
//! memory. With *double buffering* it fetches the next segment early, when
//! the current one is partly used, so a slow or briefly unavailable
//! database is hidden from callers. Meituan's Leaf (its "segment" mode)
//! documents this design. The price: a client that crashes loses the rest
//! of its segment (gaps), and IDs from different clients interleave.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// Why no ticket could be issued.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TicketError {
    /// The named server is down.
    Unavailable(String),
    /// Every server is down and no buffered IDs are left.
    AllUnavailable,
    /// A segment size of zero was requested.
    EmptySegment,
}

impl fmt::Display for TicketError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            TicketError::Unavailable(n) => write!(f, "ticket server {n} is unavailable"),
            TicketError::AllUnavailable => write!(f, "all ticket servers are unavailable"),
            TicketError::EmptySegment => write!(f, "segment size must be at least 1"),
        }
    }
}

impl std::error::Error for TicketError {}

/// A range of tickets `next, next + stride, ...` (`remaining` of them).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Segment {
    /// The next ticket to hand out.
    pub next: u64,
    /// Tickets left in the segment.
    pub remaining: u64,
    /// Distance between tickets (the server's increment).
    pub stride: u64,
}

impl Segment {
    /// Take one ticket from the front.
    pub fn take(&mut self) -> Option<u64> {
        if self.remaining == 0 {
            return None;
        }
        let id = self.next;
        self.next += self.stride;
        self.remaining -= 1;
        Some(id)
    }
}

/// One ticket server: an auto-increment counter with an offset and an
/// increment, like a MySQL table with `auto_increment_offset` and
/// `auto_increment_increment`. Failure is injected with [`set_up`](Self::set_up).
#[derive(Debug, Clone)]
pub struct TicketServer {
    name: String,
    next: u64,
    increment: u64,
    up: bool,
    requests: u64,
}

impl TicketServer {
    /// A server handing out `offset, offset + increment, ...` (offset >= 1,
    /// increment >= 1; zeros are raised to 1).
    pub fn new(name: &str, offset: u64, increment: u64) -> Self {
        TicketServer {
            name: name.to_string(),
            next: offset.max(1),
            increment: increment.max(1),
            up: true,
            requests: 0,
        }
    }

    /// The server's name.
    pub fn name(&self) -> &str {
        &self.name
    }

    /// Bring the server up or take it down.
    pub fn set_up(&mut self, up: bool) {
        self.up = up;
    }

    /// Whether the server is up.
    pub fn is_up(&self) -> bool {
        self.up
    }

    /// Requests (round trips) the server has answered.
    pub fn requests(&self) -> u64 {
        self.requests
    }

    /// One ticket: one round trip.
    pub fn next_ticket(&mut self) -> Result<u64, TicketError> {
        Ok(self.allocate(1)?.next)
    }

    /// `size` tickets in one round trip. The counter jumps past the whole
    /// range at once, so no other client can receive any of them.
    pub fn allocate(&mut self, size: u64) -> Result<Segment, TicketError> {
        if !self.up {
            return Err(TicketError::Unavailable(self.name.clone()));
        }
        if size == 0 {
            return Err(TicketError::EmptySegment);
        }
        self.requests += 1;
        let seg = Segment {
            next: self.next,
            remaining: size,
            stride: self.increment,
        };
        self.next += size * self.increment;
        Ok(seg)
    }
}

/// Flickr's pair of ticket servers: odd numbers from "A", even from "B",
/// used in turn, each covering for the other when it is down.
#[derive(Debug, Clone)]
pub struct TicketPair {
    servers: [TicketServer; 2],
    turn: usize,
}

impl Default for TicketPair {
    fn default() -> Self {
        Self::new()
    }
}

impl TicketPair {
    /// Server "A" (1, 3, 5, ...) and server "B" (2, 4, 6, ...).
    pub fn new() -> Self {
        TicketPair {
            servers: [TicketServer::new("A", 1, 2), TicketServer::new("B", 2, 2)],
            turn: 0,
        }
    }

    /// Bring server `name` ("A" or "B") up or down. Unknown names are ignored.
    pub fn set_up(&mut self, name: &str, up: bool) {
        for s in &mut self.servers {
            if s.name == name {
                s.set_up(up);
            }
        }
    }

    /// The two servers, for inspection.
    pub fn servers(&self) -> &[TicketServer; 2] {
        &self.servers
    }

    /// `size` tickets from the server whose turn it is, or from the other one
    /// if that is down. Returns the segment and the server's name.
    pub fn allocate(&mut self, size: u64) -> Result<(Segment, String), TicketError> {
        for attempt in 0..2 {
            let i = (self.turn + attempt) % 2;
            match self.servers[i].allocate(size) {
                Ok(seg) => {
                    self.turn = (i + 1) % 2;
                    return Ok((seg, self.servers[i].name.clone()));
                }
                Err(TicketError::Unavailable(_)) => continue,
                Err(e) => return Err(e),
            }
        }
        Err(TicketError::AllUnavailable)
    }

    /// One ticket (round trip per ID, like Flickr's original design).
    pub fn next_ticket(&mut self) -> Result<u64, TicketError> {
        Ok(self.allocate(1)?.0.next)
    }
}

/// A client-side ID cache with double buffering over a [`TicketPair`].
///
/// It serves IDs from the current segment. Once the current segment has
/// `refill_below` or fewer tickets left it fetches the next one; if that
/// fetch fails it simply tries again on the next call, and callers notice
/// nothing until both segments are empty.
#[derive(Debug, Clone)]
pub struct SegmentAllocator {
    source: TicketPair,
    segment_size: u64,
    refill_below: u64,
    current: Option<Segment>,
    buffered: Option<Segment>,
    fetches: u64,
    failed_fetches: u64,
}

impl SegmentAllocator {
    /// Segments of `segment_size` tickets; prefetch when `refill_below` or
    /// fewer are left in the current one (Leaf uses about 10% used, i.e.
    /// `refill_below = 0.9 x size`; smaller values fetch later).
    pub fn new(
        source: TicketPair,
        segment_size: u64,
        refill_below: u64,
    ) -> Result<Self, TicketError> {
        if segment_size == 0 {
            return Err(TicketError::EmptySegment);
        }
        Ok(SegmentAllocator {
            source,
            segment_size,
            refill_below: refill_below.min(segment_size),
            current: None,
            buffered: None,
            fetches: 0,
            failed_fetches: 0,
        })
    }

    fn fetch(&mut self) -> Option<Segment> {
        match self.source.allocate(self.segment_size) {
            Ok((seg, _)) => {
                self.fetches += 1;
                Some(seg)
            }
            Err(_) => {
                self.failed_fetches += 1;
                None
            }
        }
    }

    /// The next ID.
    pub fn next_id(&mut self) -> Result<u64, TicketError> {
        if self.current.is_none_or(|s| s.remaining == 0) {
            self.current = self.buffered.take().or_else(|| self.fetch());
        }
        let mut seg = self.current.ok_or(TicketError::AllUnavailable)?;
        let id = seg.take().expect("a current segment is never empty here");
        self.current = Some(seg);
        // Prefetch after serving, so the fetch overlaps with the remaining
        // tickets instead of stalling the caller who empties the segment.
        if seg.remaining <= self.refill_below && self.buffered.is_none() {
            self.buffered = self.fetch();
        }
        Ok(id)
    }

    /// Successful segment fetches (database round trips).
    pub fn fetches(&self) -> u64 {
        self.fetches
    }

    /// Failed segment fetches.
    pub fn failed_fetches(&self) -> u64 {
        self.failed_fetches
    }

    /// Tickets left in memory (current plus buffered segment).
    pub fn cached(&self) -> u64 {
        self.current.map_or(0, |s| s.remaining) + self.buffered.map_or(0, |s| s.remaining)
    }

    /// The underlying servers, to inject failures.
    pub fn source_mut(&mut self) -> &mut TicketPair {
        &mut self.source
    }

    /// Simulate a crash and restart: everything cached in memory is lost
    /// (those tickets are never issued: gaps, but never duplicates).
    pub fn restart(&mut self) {
        self.current = None;
        self.buffered = None;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn server_counts_with_offset_and_increment() {
        let mut s = TicketServer::new("A", 1, 2);
        assert_eq!(
            (s.next_ticket(), s.next_ticket(), s.next_ticket()),
            (Ok(1), Ok(3), Ok(5))
        );
        assert_eq!(s.requests(), 3);
        let seg = s.allocate(4).unwrap();
        assert_eq!(
            seg,
            Segment {
                next: 7,
                remaining: 4,
                stride: 2
            }
        );
        assert_eq!(s.next_ticket(), Ok(15));
        assert_eq!(s.allocate(0), Err(TicketError::EmptySegment));
        assert_eq!(s.name(), "A");
        let z = TicketServer::new("Z", 0, 0);
        assert_eq!((z.next, z.increment), (1, 1));
    }

    #[test]
    fn segment_take() {
        let mut seg = Segment {
            next: 10,
            remaining: 2,
            stride: 5,
        };
        assert_eq!(
            (seg.take(), seg.take(), seg.take()),
            (Some(10), Some(15), None)
        );
    }

    #[test]
    fn pair_alternates_odd_and_even_and_fails_over() {
        let mut p = TicketPair::new();
        let ids: Vec<u64> = (0..4).map(|_| p.next_ticket().unwrap()).collect();
        assert_eq!(ids, vec![1, 2, 3, 4]);
        p.set_up("A", false);
        assert_eq!((p.next_ticket(), p.next_ticket()), (Ok(6), Ok(8)));
        p.set_up("B", false);
        assert_eq!(p.next_ticket(), Err(TicketError::AllUnavailable));
        p.set_up("A", true);
        assert_eq!(p.next_ticket(), Ok(5));
        assert!(p.servers()[0].is_up() && !p.servers()[1].is_up());
        assert_eq!(TicketPair::default().servers()[1].name(), "B");
    }

    #[test]
    fn allocator_fetches_one_segment_per_many_ids() {
        let mut a = SegmentAllocator::new(TicketPair::new(), 10, 2).unwrap();
        let ids: Vec<u64> = (0..25).map(|_| a.next_id().unwrap()).collect();
        // A: 1,3,...,19 ; B: 2,4,...,20 ; A: 21,23,...
        assert_eq!(&ids[..3], &[1, 3, 5]);
        assert_eq!(&ids[10..13], &[2, 4, 6]);
        assert_eq!(ids[20], 21);
        assert_eq!(a.fetches(), 3);
        let unique: std::collections::BTreeSet<u64> = ids.iter().copied().collect();
        assert_eq!(unique.len(), 25);
    }

    #[test]
    fn double_buffer_hides_a_short_outage() {
        let mut a = SegmentAllocator::new(TicketPair::new(), 10, 5).unwrap();
        for _ in 0..5 {
            a.next_id().unwrap(); // prefetched once 5 were left
        }
        assert_eq!((a.fetches(), a.cached()), (2, 15));
        a.source_mut().set_up("A", false);
        a.source_mut().set_up("B", false);
        for _ in 0..15 {
            a.next_id().unwrap();
        }
        assert_eq!(a.next_id(), Err(TicketError::AllUnavailable));
        assert!(a.failed_fetches() > 0);
        a.source_mut().set_up("A", true);
        assert!(a.next_id().is_ok());
    }

    #[test]
    fn restart_leaves_gaps_never_duplicates() {
        let mut a = SegmentAllocator::new(TicketPair::new(), 10, 0).unwrap();
        let first = a.next_id().unwrap();
        a.restart();
        let after = a.next_id().unwrap();
        assert_eq!(
            (first, after),
            (1, 2),
            "the rest of A's segment (3..19) is skipped"
        );
        assert_eq!(
            SegmentAllocator::new(TicketPair::new(), 0, 0).unwrap_err(),
            TicketError::EmptySegment
        );
    }

    #[test]
    fn errors_display() {
        for e in [
            TicketError::Unavailable("A".into()),
            TicketError::AllUnavailable,
            TicketError::EmptySegment,
        ] {
            assert!(!e.to_string().is_empty());
        }
    }
}
