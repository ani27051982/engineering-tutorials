/**
 * Demo that reads the ISR page's generation stamp and POSTs to /api/revalidate
 * to regenerate it on demand.
 *
 * @author Animesh Kumar Dubey
 */
import { useState } from 'react';
import { ISR_PATH } from './features';

/** Reads the "generated at" stamp out of the statically generated page's HTML. */
async function readGeneratedAt(): Promise<string> {
  const html = await (await fetch(ISR_PATH)).text();
  const doc = new DOMParser().parseFromString(html, 'text/html');
  return doc.querySelector('[data-testid="isr-generated-at"]')?.textContent ?? 'unknown';
}

/**
 * On-demand Incremental Static Regeneration (Next.js 12.1): /whats-new/isr is
 * built once by getStaticProps and served as a static file. POSTing to
 * /api/revalidate calls `res.revalidate('/whats-new/isr')`, which rebuilds it
 * and resolves when that is done, so the next request gets the new HTML.
 */
export function OnDemandIsrDemo() {
  const [stamp, setStamp] = useState<string | null>(null);
  const [status, setStatus] = useState<string | null>(null);

  async function check() {
    try {
      setStamp(await readGeneratedAt());
    } catch {
      setStamp('could not read the page');
    }
  }

  async function revalidate() {
    const ok = await fetch('/api/revalidate', { method: 'POST' }).then(
      (response) => response.ok,
      () => false, // no answer at all
    );
    setStatus(ok ? 'Regenerated' : 'Revalidation failed');
    await check();
  }

  return (
    <div data-testid="whatsnew-demo" className="card">
      <div className="row">
        <button type="button" onClick={check}>
          Read the static page
        </button>
        <button type="button" onClick={revalidate}>
          Revalidate it now
        </button>
      </div>
      {status && <p data-testid="isr-status">{status}</p>}
      {stamp && (
        <p>
          Page generated at <span data-testid="isr-stamp">{stamp}</span>
        </p>
      )}
    </div>
  );
}
