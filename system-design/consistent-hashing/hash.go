// Package chash is a teaching implementation of consistent hashing.
//
// It answers one question, "which node owns this key?", in five ways that
// all try to keep the answer stable when the set of nodes changes:
//
//   - Ring: the classic hash ring with virtual nodes, plus replication to
//     the next N distinct physical nodes (ring.go, spread.go, movement.go);
//   - BoundedLoad: the ring with a per-node capacity so a hot key or an
//     unlucky arc cannot overload one node (bounded.go);
//   - Rendezvous: highest random weight hashing (rendezvous.go);
//   - Jump: jump consistent hash, O(1) memory for numbered buckets (jump.go);
//   - and, as the baseline every one of them beats, hash mod N (movement.go).
//
// Router (router.go) puts a Ring behind a small HTTP API so other services
// can ask where a key lives and add or remove nodes at run time.
//
// Everything is deterministic: the hash functions are fixed (never Go's
// randomised map hash) so the same key maps to the same node in every run,
// on every machine, which is what lets clients and servers agree.
//
// Author: Animesh Kumar Dubey
package chash

import "hash/fnv"

// Hash32 is the 32-bit hash used to place keys and virtual nodes on the
// ring: FNV-1a followed by the murmur3 32-bit finaliser.
//
// FNV-1a is fast and stable across runs and platforms, but on short similar
// strings such as "a#0", "a#1" its output bits are poorly mixed and virtual
// nodes clump together on the ring. The finaliser (an avalanche step) makes
// every input bit affect every output bit, which spreads them out. It is the
// same function as load-balancing/consistenthash.go so the two lessons draw
// the same ring. Not for security: anyone can construct colliding keys.
func Hash32(s string) uint32 {
	h := fnv.New32a()
	_, _ = h.Write([]byte(s))
	x := h.Sum32()
	x ^= x >> 16
	x *= 0x85ebca6b
	x ^= x >> 13
	x *= 0xc2b2ae35
	x ^= x >> 16
	return x
}

// Hash64 is FNV-1a 64 followed by the murmur3 64-bit finaliser. Jump hash
// needs a 64-bit key, and rendezvous hashing compares scores, where 64 bits
// make ties practically impossible.
func Hash64(s string) uint64 {
	h := fnv.New64a()
	_, _ = h.Write([]byte(s))
	return fmix64(h.Sum64())
}

// fmix64 is murmur3's 64-bit finaliser: a cheap bijection with good
// avalanche, used to turn a weakly mixed value into a well mixed one.
func fmix64(x uint64) uint64 {
	x ^= x >> 33
	x *= 0xff51afd7ed558ccd
	x ^= x >> 33
	x *= 0xc4ceb9fe1a85ec53
	x ^= x >> 33
	return x
}
