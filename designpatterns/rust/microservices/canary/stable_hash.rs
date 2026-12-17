//! Stable bucketing with FNV-1a (32 bit), shared by the canary and
//! feature-flag lessons.
//!
//! A user must land in the same bucket on every request, on every server and
//! in every language, or they would flip between versions. Rust's
//! `DefaultHasher` is randomly seeded per process (and may change between
//! releases), so the algorithm is spelled out here:
//!
//! ```text
//! h = 2166136261
//! for each UTF-8 byte b:  h = (h XOR b) * 16777619   (mod 2^32)
//! ```
//!
//! Author: Animesh Kumar Dubey

/// FNV-1a 32-bit offset basis.
pub const FNV_OFFSET_BASIS: u32 = 2_166_136_261;
/// FNV-1a 32-bit prime.
pub const FNV_PRIME: u32 = 16_777_619;

/// FNV-1a 32-bit hash of the UTF-8 bytes of `text`.
///
/// ```
/// use designpatterns::microservices::canary::fnv1a32;
/// assert_eq!(fnv1a32(""), 2_166_136_261);
/// assert_eq!(fnv1a32("zoë"), 1_125_401_212); // 4 bytes, not 3 chars
/// ```
pub fn fnv1a32(text: &str) -> u32 {
    // `as_bytes` is the UTF-8 encoding; `wrapping_mul` is "mod 2^32" and,
    // unlike `*`, never panics on overflow in debug builds.
    text.as_bytes().iter().fold(FNV_OFFSET_BASIS, |h, &b| {
        (h ^ u32::from(b)).wrapping_mul(FNV_PRIME)
    })
}

/// Bucket 0..99 of `key`; the same key always gives the same bucket.
pub fn stable_bucket(key: &str) -> u32 {
    fnv1a32(key) % 100
}
