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
