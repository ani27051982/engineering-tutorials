/**
 * Demo that renders title and meta description tags in the tree, hoisted to the
 * head, changing with a click count.
 *
 * @author Animesh Kumar Dubey
 */
import { useState } from 'react';

/**
 * Document metadata. `<title>`, `<meta>` and `<link>` rendered anywhere in
 * the tree are hoisted into `<head>` by React 19, no react-helmet needed.
 * Every page in this app renders its own `<title>`.
 */
export function MetadataDemo() {
  const [count, setCount] = useState(0);
  return (
    <>
      {count > 0 && (
        <>
          <title>{`Clicked ${count} times · React 19 tutorial`}</title>
          <meta name="description" content={`The metadata demo was clicked ${count} times`} />
        </>
      )}
      <button type="button" onClick={() => setCount((c) => c + 1)}>
        Change the page title
      </button>
      <p className="muted">Look at the browser tab after clicking.</p>
    </>
  );
}
