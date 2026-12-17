/**
 * Demo button that reads the generated document title and theme-color meta tag
 * from the metadata and viewport exports.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { useState } from 'react';

/**
 * Reads the <title> and the theme-color <meta> that Next.js generated from
 * the `metadata` and `viewport` exports.
 */
export function ViewportDemo() {
  const [read, setRead] = useState<{ title: string; themeColor: string } | null>(null);
  return (
    <div data-testid="whatsnew-demo" className="card">
      <button
        type="button"
        onClick={() =>
          setRead({
            title: document.title,
            themeColor: document.querySelector('meta[name="theme-color"]')?.getAttribute('content') ?? 'none',
          })
        }
      >
        Read the generated head tags
      </button>
      {read && (
        <p>
          title: <span data-testid="document-title">{read.title}</span>, theme-color:{' '}
          <span data-testid="theme-color">{read.themeColor}</span>
        </p>
      )}
    </div>
  );
}
