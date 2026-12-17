/**
 * Demo button that reads and displays document.title as built from the Metadata
 * API exports.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { useState } from 'react';

/** Reads document.title, which Next.js built from the page's `metadata` export and the layout's template. */
export function MetadataDemo() {
  const [title, setTitle] = useState<string | null>(null);
  return (
    <div data-testid="whatsnew-demo" className="card">
      <button type="button" onClick={() => setTitle(document.title)}>
        Read this page&apos;s &lt;title&gt;
      </button>
      {title !== null && <p data-testid="document-title">{title}</p>}
    </div>
  );
}
