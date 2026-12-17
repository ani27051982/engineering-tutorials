/**
 * Not-found page rendered for unknown URLs and notFound calls, with a link back
 * to the home page.
 *
 * @author Animesh Kumar Dubey
 */
import Link from 'next/link';

/** Rendered for unknown URLs and for notFound() calls, inside the root layout. */
export default function NotFound() {
  return (
    <>
      <h1>Page not found</h1>
      <p>
        <Link href="/">Back to the home page</Link>
      </p>
    </>
  );
}
