/**
 * Default-exported greeting component that the lazy-loading demo fetches as its
 * own code-split chunk.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';

/** Loaded on demand by LazyDemo: it ends up in its own chunk in the build. */
export default function LazyGreeting() {
  return <p data-testid="lazy-greeting">Hello from a lazily loaded chunk!</p>;
}
