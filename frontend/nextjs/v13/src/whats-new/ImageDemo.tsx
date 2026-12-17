/**
 * Demo of Next.js 13 next/image rendering a statically imported kite image with
 * a button that toggles its size.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import Image from 'next/image';
import { useState } from 'react';
import kite from './kite.png';

/**
 * next/image in Next.js 13 (formerly next/future/image): one <img>, native
 * lazy loading, required alt. A static import supplies width and height.
 */
export function ImageDemo() {
  const [size, setSize] = useState(96);
  return (
    <div data-testid="whatsnew-demo" className="card">
      <Image src={kite} alt="A kite" width={size} height={size} />
      <p>
        <button type="button" onClick={() => setSize((s) => (s === 96 ? 48 : 96))}>
          {size === 96 ? 'Shrink' : 'Grow'}
        </button>{' '}
        <span data-testid="image-size">
          {size}×{size}
        </span>
      </p>
    </div>
  );
}
