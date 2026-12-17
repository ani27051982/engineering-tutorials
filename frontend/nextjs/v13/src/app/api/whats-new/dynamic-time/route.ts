/**
 * Force-dynamic GET route handler that returns the current time computed on
 * every request.
 *
 * @author Animesh Kumar Dubey
 */
import { NextResponse } from 'next/server';

/** Opt out of the static default: run on every request. */
export const dynamic = 'force-dynamic';

/** The same handler as static-time, but computed per request. */
export function GET() {
  return NextResponse.json({ time: new Date().toISOString() });
}
