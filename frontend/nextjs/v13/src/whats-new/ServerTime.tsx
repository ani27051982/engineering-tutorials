/**
 * A Server Component (no 'use client'): it runs during rendering on the
 * server and sends only its output. Date formatting libraries, database
 * clients and secrets used here add nothing to the browser bundle.
 *
 * @author Animesh Kumar Dubey
 */
export function ServerTime() {
  return (
    <p>
      Rendered on the server at <time data-testid="server-time">{new Date().toISOString()}</time>
    </p>
  );
}
