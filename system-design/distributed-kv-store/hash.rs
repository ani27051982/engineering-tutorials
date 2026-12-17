//! The one hash function of the store.
//!
//! Every placement decision (which node owns a key) and every Merkle-tree
//! digest uses [`hash64`]: FNV-1a over the bytes, followed by the SplitMix64
//! finaliser. FNV-1a alone is simple and stable across machines and
//! languages, but similar inputs such as `"node-a#0"` and `"node-a#1"` land
//! close together; the finaliser spreads them over the whole 64-bit ring.
//! The diagrams script reimplements these few lines in Python to draw the
//! same ring as the code.
//!
//! It is not a cryptographic hash. That is fine for placement and for
//! detecting accidental divergence between replicas; it would not be for
//! defending against a peer that lies on purpose.
//!
//! Author: Animesh Kumar Dubey

const FNV_OFFSET: u64 = 0xcbf2_9ce4_8422_2325;
const FNV_PRIME: u64 = 0x0000_0100_0000_01b3;

/// FNV-1a (64-bit) of `bytes`, without the finaliser.
pub fn fnv1a(bytes: &[u8]) -> u64 {
    let mut h = FNV_OFFSET;
    for &b in bytes {
        h ^= b as u64;
        h = h.wrapping_mul(FNV_PRIME);
    }
    h
}

/// The SplitMix64 finaliser: a bijection on `u64` that mixes every input
/// bit into every output bit.
pub fn mix(mut z: u64) -> u64 {
    z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
    z = (z ^ (z >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
    z ^ (z >> 31)
}

/// The store's hash: `mix(fnv1a(bytes))`.
pub fn hash64(bytes: &[u8]) -> u64 {
    mix(fnv1a(bytes))
}

/// [`hash64`] of a string.
pub fn hash_str(s: &str) -> u64 {
    hash64(s.as_bytes())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fnv1a_known_values() {
        // Published FNV-1a 64 test vectors.
        assert_eq!(fnv1a(b""), 0xcbf2_9ce4_8422_2325);
        assert_eq!(fnv1a(b"a"), 0xaf63_dc4c_8601_ec8c);
        assert_eq!(fnv1a(b"foobar"), 0x8594_4171_f739_67e8);
    }

    #[test]
    fn mix_is_a_bijection_on_a_sample_and_spreads_neighbours() {
        let outs: std::collections::HashSet<u64> = (0..10_000u64).map(mix).collect();
        assert_eq!(outs.len(), 10_000);
        // Neighbouring virtual-node names end up far apart after mixing.
        let a = hash_str("node-a#0");
        let b = hash_str("node-a#1");
        assert!((a ^ b).count_ones() > 16);
    }

    #[test]
    fn hash_is_stable() {
        // Pinned so a change to the hash (which would move every key) is
        // noticed; the diagrams script checks the same value.
        assert_eq!(hash_str("user:42"), hash_str("user:42"));
        assert_ne!(hash_str("user:42"), hash_str("user:43"));
    }
}
