/**
 * Page shown for unknown paths with a page-not-found heading and a link back to
 * the start.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import { Link } from 'react-router-dom';

/** Shown for any path the route table does not know. */
export function NotFoundPage() {
  return (
    <>
      <h1>Page not found</h1>
      <p>
        <Link to="/">Back to the start</Link>
      </p>
    </>
  );
}
