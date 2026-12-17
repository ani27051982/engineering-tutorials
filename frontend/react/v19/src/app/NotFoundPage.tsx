/**
 * Page shown for unknown paths that sets its document title and links back to
 * the start.
 *
 * @author Animesh Kumar Dubey
 */
import { Link } from 'react-router';

/** Shown for any path the route table does not know. */
export function NotFoundPage() {
  return (
    <>
      <title>Page not found · React 19 tutorial</title>
      <h1>Page not found</h1>
      <p>
        <Link to="/">Back to the start</Link>
      </p>
    </>
  );
}
