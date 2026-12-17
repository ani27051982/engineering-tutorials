/**
 * Demo of next/future/image rendering a statically imported kite image with a
 * button that toggles its size.
 *
 * @author Animesh Kumar Dubey
 */
import Image from 'next/future/image';
import { useState } from 'react';
import kite from './kite.png';

/**
 * `next/future/image` (stable in 12.3, the default `next/image` from 13):
 * renders a single `<img>` with native lazy loading, no wrapper `<span>`s,
 * and requires `alt`. A static import gives width and height, so the
 * browser reserves the space and the layout does not jump.
 */
export function FutureImageDemo() {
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
