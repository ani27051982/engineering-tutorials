/**
 * GET route handler returning the current time, which Next.js 13 treats as
 * static and caches at build time.
 *
 * @author Animesh Kumar Dubey
 */
import { NextResponse } from 'next/server';

/**
 * In Next.js 13 and 14 a GET route handler that reads nothing from the
 * request is static: it runs once at build time and every request gets that
 * cached response. (Next.js 15 flips this default.)
 */
export function GET() {
  return NextResponse.json({ time: new Date().toISOString() });
}
