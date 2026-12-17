/**
 * Demo that fetches the time from the static and dynamic GET route handlers and
 * shows both results.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { useState } from 'react';

async function readTime(path: string): Promise<string> {
  const response = await fetch(path);
  const body = (await response.json()) as { time: string };
  return body.time;
}

/**
 * Calls two GET route handlers that return "now". The static one was
 * evaluated at build time, so it always answers the same time; the dynamic
 * one (`export const dynamic = 'force-dynamic'`) answers the current time.
 */
export function RouteHandlerDemo() {
  const [times, setTimes] = useState<{ static: string; dynamic: string } | null>(null);
  const [error, setError] = useState(false);

  async function load() {
    try {
      const [staticTime, dynamicTime] = await Promise.all([
        readTime('/api/whats-new/static-time'),
        readTime('/api/whats-new/dynamic-time'),
      ]);
      setTimes({ static: staticTime, dynamic: dynamicTime });
      setError(false);
    } catch {
      setError(true);
    }
  }

  return (
    <div data-testid="whatsnew-demo" className="card">
      <button type="button" onClick={load}>
        Ask both route handlers for the time
      </button>
      {error && <p>Request failed</p>}
      {times && (
        <ul>
          <li>
            Static GET handler: <span data-testid="static-time">{times.static}</span>
          </li>
          <li>
            Dynamic GET handler: <span data-testid="dynamic-time">{times.dynamic}</span>
          </li>
        </ul>
      )}
    </div>
  );
}
