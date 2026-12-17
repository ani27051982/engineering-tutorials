// Hand-written FNV-1a 32-bit hash and StableBucket, which puts each key in a
// fixed bucket from 0 to 99 for canary routing.
//
// Author: Animesh Kumar Dubey

package canary

// FNV-1a 32-bit parameters.
const (
	FNVOffsetBasis uint32 = 2166136261
	FNVPrime       uint32 = 16777619
)

// FNV1a32 is the FNV-1a 32-bit hash of the UTF-8 bytes of text.
//
// A user must land in the same bucket on every request, on every server and
// in every language, or they would flip between versions. Go's map hash is
// seeded per process and hash/fnv would hide the two lines that matter, so
// the algorithm is spelled out: uint32 arithmetic wraps mod 2^32 by itself.
func FNV1a32(text string) uint32 {
	h := FNVOffsetBasis
	// Ranging over []byte(text) visits bytes; ranging over text would visit
	// runes and hash "ë" as one value instead of two bytes.
	for _, b := range []byte(text) {
		h ^= uint32(b)
		h *= FNVPrime
	}
	return h
}

// StableBucket returns the bucket 0..99 of key; the same key always gives
// the same bucket.
func StableBucket(key string) int {
	return int(FNV1a32(key) % 100)
}
