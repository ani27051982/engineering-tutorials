/**
 * Client demo that repeatedly calls the uncached time route handler and lists
 * the three latest server times.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { useState } from 'react';

/** Where the demo's route handler lives. */
export const TIME_URL = '/api/whats-new/time';

/**
 * Calls the uncached GET route handler and lists the answers: each click
 * shows a new time, because Next.js 15 no longer caches GET handlers (or
 * fetch() calls) unless you ask it to.
 */
export function TimeDemo() {
  const [times, setTimes] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);

  async function ask() {
    try {
      const response = await fetch(TIME_URL);
      const body = (await response.json()) as { now: string };
      setTimes((t) => [body.now, ...t].slice(0, 3));
      setError(null);
    } catch {
      setError('Could not reach the route handler');
    }
  }

  return (
    <div data-testid="whatsnew-demo" className="card">
      <button type="button" onClick={ask}>
        Ask the server for the time
      </button>
      {error && <p className="error">{error}</p>}
      <ul data-testid="server-times">
        {times.map((t, i) => (
          <li key={`${t}-${i}`}>{t}</li>
        ))}
      </ul>
    </div>
  );
}
