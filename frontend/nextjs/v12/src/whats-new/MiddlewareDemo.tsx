/**
 * Demo that calls /api/middleware-demo and shows the message with the
 * x-handled-by header added by middleware.
 *
 * @author Animesh Kumar Dubey
 */
import { useState } from 'react';

/**
 * Calls /api/middleware-demo. The API route itself only returns a message;
 * the `x-handled-by` header on the response was added by src/middleware.ts,
 * which ran first.
 */
export function MiddlewareDemo() {
  const [result, setResult] = useState<string | null>(null);

  async function run() {
    try {
      const response = await fetch('/api/middleware-demo');
      const body = (await response.json()) as { message: string };
      setResult(`${body.message} (x-handled-by: ${response.headers.get('x-handled-by') ?? 'missing'})`);
    } catch {
      setResult('Request failed');
    }
  }

  return (
    <div data-testid="whatsnew-demo" className="card">
      <button type="button" onClick={run}>
        Call the API through middleware
      </button>
      {result && <p data-testid="middleware-result">{result}</p>}
    </div>
  );
}
