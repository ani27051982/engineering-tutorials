/**
 * An in-memory log of server events for the after() demo. Fine for one
 * `next start` process; a real app would send these to its logging or
 * analytics service (which is exactly the kind of work after() is for).
 *
 * @author Animesh Kumar Dubey
 */
import 'server-only';

/** One logged event. */
export interface ServerEvent {
  at: string;
  kind: 'sign-in' | 'visit';
}

const MAX_EVENTS = 5;
let events: ServerEvent[] = [];

/** Adds an event, keeping the newest five. */
export function recordEvent(kind: ServerEvent['kind'], at: Date = new Date()): void {
  events = [{ at: at.toISOString(), kind }, ...events].slice(0, MAX_EVENTS);
}

/** Newest first. */
export function recentEvents(): ServerEvent[] {
  return events;
}

/** Test helper. */
export function clearEvents(): void {
  events = [];
}
