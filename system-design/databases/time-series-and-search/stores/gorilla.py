"""Gorilla compression: delta-of-delta timestamps and XOR floats, in one chunk.

A raw sample is a 64-bit timestamp and a 64-bit float: 16 bytes. Monitoring
data is very regular (a scrape every 10 s, a counter that grows a little, a
gauge that often repeats), and Facebook's Gorilla paper (Pelkonen et al.,
VLDB 2015) showed how to store such a sample in about 1.4 bytes. Prometheus
uses the same scheme for its "XOR chunks" (up to 120 samples each), with
millisecond timestamps. This module implements it bit by bit.

Timestamps: the first is written whole (64 bits). After that the encoder
keeps the previous delta and writes the *delta of the delta* (``dod``):

=============================  ==========================
``dod``                        bits written
=============================  ==========================
0 (perfectly regular scrape)   ``0`` (1 bit)
fits in 14 bits (+-8 s)        ``10`` + 14 bits
fits in 17 bits (+-65 s)       ``110`` + 17 bits
fits in 20 bits (+-524 s)      ``1110`` + 20 bits
anything else                  ``1111`` + 64 bits
=============================  ==========================

Values: the first is written whole (64 bits). After that the encoder XORs the
value's bits with the previous value's bits. Equal values XOR to zero (1 bit).
Otherwise only the "meaningful" bits between the leading and trailing zeros
are written: ``10`` + the bits, when they fit inside the previous window, or
``11`` + 5 bits of leading-zero count + 6 bits of length + the bits.

Values that change in their low mantissa bits every time (a gauge with two
decimals, random floats) compress badly; integers that grow slowly (counters)
and repeated values compress well. :func:`encoding_breakdown` reports which
case each sample hit, so the README can show *why* a series costs what it costs.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import struct
from collections.abc import Iterable

_D = struct.Struct(">d")
_Q = struct.Struct(">Q")
MASK64 = (1 << 64) - 1

#: Prometheus cuts a new chunk after 120 samples (20 minutes at a 15 s interval).
SAMPLES_PER_CHUNK = 120
#: A raw sample: 8-byte timestamp + 8-byte float.
RAW_SAMPLE_BYTES = 16

# (prefix value, prefix bit count, payload bits) per dod bucket, smallest first.
_DOD_BUCKETS = ((0b10, 2, 14), (0b110, 3, 17), (0b1110, 4, 20))


def float_bits(v: float) -> int:
    """The IEEE 754 bits of ``v`` as an unsigned 64-bit integer."""
    return _Q.unpack(_D.pack(v))[0]


def bits_float(b: int) -> float:
    """Inverse of :func:`float_bits`."""
    return _D.unpack(_Q.pack(b))[0]


def _fits(x: int, nbits: int) -> bool:
    """Prometheus's bitRange: ``-(2^(n-1) - 1) <= x <= 2^(n-1)``."""
    return -((1 << (nbits - 1)) - 1) <= x <= (1 << (nbits - 1))


class XORChunk:
    """One Gorilla-compressed chunk of up to :data:`SAMPLES_PER_CHUNK` in-order samples.

    The bit stream is kept in a Python integer (a chunk is a few hundred
    bytes, so shifting it is cheap). Samples must be appended in strictly
    increasing time order; out-of-order samples go to a separate buffer in
    :mod:`stores.tsdb`, exactly as in Prometheus.
    """

    __slots__ = ("_bits", "nbits", "count", "min_t", "max_t", "_delta", "_vbits", "_lead", "_trail", "stats")

    def __init__(self, stats: bool = False) -> None:
        """Start an empty chunk; ``stats=True`` counts which encoding case every sample hit."""
        self._bits = 0
        self.nbits = 0
        self.count = 0
        self.min_t = 0
        self.max_t = 0
        self._delta = 0
        self._vbits = 0
        self._lead = 0xFF  # no previous XOR window yet
        self._trail = 0
        self.stats: dict[str, int] | None = {} if stats else None

    def _write(self, value: int, n: int) -> None:
        self._bits = (self._bits << n) | (value & ((1 << n) - 1))
        self.nbits += n

    def _stat(self, name: str) -> None:
        if self.stats is not None:
            self.stats[name] = self.stats.get(name, 0) + 1

    @property
    def full(self) -> bool:
        """True once the chunk holds :data:`SAMPLES_PER_CHUNK` samples."""
        return self.count >= SAMPLES_PER_CHUNK

    @property
    def size_bytes(self) -> int:
        """Encoded size, rounded up to whole bytes."""
        return (self.nbits + 7) // 8

    def append(self, t: int, v: float) -> None:
        """Append one sample; ``t`` must be later than the last one."""
        vb = _Q.unpack(_D.pack(v))[0]
        if self.count == 0:
            self._write(t & MASK64, 64)
            self._write(vb, 64)
            self.min_t = self.max_t = t
            self._vbits = vb
            self.count = 1
            self._stat("first_sample")
            return
        if t <= self.max_t:
            raise ValueError(f"out of order: {t} after {self.max_t}")
        delta = t - self.max_t
        dod = delta - self._delta
        if dod == 0:
            self._write(0, 1)
            self._stat("dod_0")
        else:
            for prefix, plen, payload in _DOD_BUCKETS:
                if _fits(dod, payload):
                    self._write(prefix, plen)
                    self._write(dod, payload)
                    self._stat(f"dod_{payload}bit")
                    break
            else:
                self._write(0b1111, 4)
                self._write(dod & MASK64, 64)
                self._stat("dod_64bit")
        self._delta = delta
        self.max_t = t

        x = vb ^ self._vbits
        if x == 0:
            self._write(0, 1)
            self._stat("value_same")
        else:
            lead = 64 - x.bit_length()
            if lead > 31:
                lead = 31
            trail = (x & -x).bit_length() - 1
            if self._lead != 0xFF and lead >= self._lead and trail >= self._trail:
                sig = 64 - self._lead - self._trail
                self._write(0b10, 2)
                self._write(x >> self._trail, sig)
                self._stat("value_in_window")
            else:
                sig = 64 - lead - trail
                self._write(0b11, 2)
                self._write(lead, 5)
                self._write(sig & 63, 6)  # 64 meaningful bits is written as 0
                self._write(x >> trail, sig)
                self._lead, self._trail = lead, trail
                self._stat("value_new_window")
        self._vbits = vb
        self.count += 1

    def samples(self) -> list[tuple[int, float]]:
        """Decode the whole chunk."""
        return decode(self._bits, self.nbits, self.count)

    def to_bytes(self) -> bytes:
        """The bit stream padded with zero bits to whole bytes (what a block file stores)."""
        pad = self.size_bytes * 8 - self.nbits
        return (self._bits << pad).to_bytes(self.size_bytes, "big") if self.nbits else b""


def decode(bits: int, nbits: int, count: int) -> list[tuple[int, float]]:
    """Decode ``count`` samples from a bit stream of ``nbits`` bits held in ``bits``."""
    pos = 0

    def read(n: int) -> int:
        nonlocal pos
        pos += n
        return (bits >> (nbits - pos)) & ((1 << n) - 1)

    def signed(x: int, n: int) -> int:
        return x - (1 << n) if x > (1 << (n - 1)) else x

    out: list[tuple[int, float]] = []
    if count == 0:
        return out
    t = read(64)
    if t >= 1 << 63:
        t -= 1 << 64
    vb = read(64)
    out.append((t, bits_float(vb)))
    delta, lead, trail = 0, 0, 0
    for _ in range(count - 1):
        if read(1) == 0:
            dod = 0
        elif read(1) == 0:
            dod = signed(read(14), 14)
        elif read(1) == 0:
            dod = signed(read(17), 17)
        elif read(1) == 0:
            dod = signed(read(20), 20)
        else:
            dod = read(64)
            if dod >= 1 << 63:
                dod -= 1 << 64
        delta += dod
        t += delta
        if read(1) == 1:
            if read(1) == 1:
                lead = read(5)
                sig = read(6) or 64
                trail = 64 - lead - sig
            else:
                sig = 64 - lead - trail
            vb ^= read(sig) << trail
        out.append((t, bits_float(vb)))
    return out


def chunk_from(samples: Iterable[tuple[int, float]], stats: bool = False) -> XORChunk:
    """Encode ``samples`` (in time order) into one chunk."""
    c = XORChunk(stats=stats)
    for t, v in samples:
        c.append(t, v)
    return c


def encode_series(samples: list[tuple[int, float]], per_chunk: int = SAMPLES_PER_CHUNK) -> list[XORChunk]:
    """Encode a whole series into chunks of ``per_chunk`` samples."""
    return [chunk_from(samples[i:i + per_chunk]) for i in range(0, len(samples), per_chunk)]


def encoding_breakdown(samples: list[tuple[int, float]], per_chunk: int = SAMPLES_PER_CHUNK) -> dict:
    """Bytes per sample, compression ratio and how often each encoding case was hit."""
    cases: dict[str, int] = {}
    total = 0
    for i in range(0, len(samples), per_chunk):
        c = chunk_from(samples[i:i + per_chunk], stats=True)
        total += c.size_bytes
        for k, v in c.stats.items():
            cases[k] = cases.get(k, 0) + v
    n = len(samples)
    return {
        "samples": n,
        "bytes": total,
        "bytes_per_sample": round(total / n, 3) if n else 0.0,
        "ratio": round(RAW_SAMPLE_BYTES * n / total, 2) if total else 0.0,
        "cases": dict(sorted(cases.items())),
    }
