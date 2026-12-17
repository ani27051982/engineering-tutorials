/**
 * Example 5 (core): HTTP byte-range requests (RFC 9110, section 14).
 *
 * Players and CDNs often fetch part of a file: seeking inside a single
 * MP4, fetching a byte range of a segment, resuming a broken download.
 * The client sends `Range: bytes=...` and the server answers
 *
 *   206 Partial Content    Content-Range: bytes start-end/size
 *   416 Range Not Satisfiable   Content-Range carries only the size ("bytes", an asterisk, "/size")
 *   200 OK, whole body     when it chooses to ignore the header
 *
 * Forms of a single range (positions are inclusive, zero-based):
 *   bytes=0-499     first 500 bytes
 *   bytes=500-      from byte 500 to the end
 *   bytes=-500      the *last* 500 bytes (a suffix, not "0 to 500")
 *
 * A server may ignore a Range header it does not support. This one ignores
 * multiple ranges (they need a multipart/byteranges body), other units and
 * syntactically invalid ranges, and serves the whole body with 200.
 * @module range
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @param {string|undefined} header the Range request header
 * @param {number} size total length of the representation
 * @returns {null | {start: number, end: number} | {unsatisfiable: true}}
 *   null = ignore the header and send 200 with the whole body
 */
export function parseRange(header, size) {
  if (typeof header !== 'string') return null;
  const m = /^\s*bytes\s*=\s*(.*)$/i.exec(header);
  if (!m) return null;
  const spec = m[1].trim();
  if (spec.includes(',')) return null;
  const r = /^(\d*)-(\d*)$/.exec(spec);
  if (!r || (r[1] === '' && r[2] === '')) return null;
  if (r[1] === '') {
    // Suffix range: the last N bytes. "-0" asks for nothing.
    const n = Number(r[2]);
    if (n === 0 || size === 0) return { unsatisfiable: true };
    return { start: Math.max(0, size - n), end: size - 1 };
  }
  const start = Number(r[1]);
  const last = r[2] === '' ? Infinity : Number(r[2]);
  if (last < start) return null; // invalid range-spec: ignore the header
  if (start >= size) return { unsatisfiable: true };
  return { start, end: Math.min(last, size - 1) };
}

/**
 * The Content-Range value for a satisfiable or unsatisfiable range.
 * @param {{start: number, end: number}|null} range null for 416
 * @param {number} size
 * @returns {string}
 */
export function contentRange(range, size) {
  return range ? `bytes ${range.start}-${range.end}/${size}` : `bytes */${size}`;
}
