import React, { Component } from 'react';
import { Link } from 'react-router-dom';

/** Shown for any path the route table does not know. */
export class NotFoundPage extends Component<{}, {}> {
  render() {
    return (
      <div>
        <h1>Page not found</h1>
        <p>
          <Link to="/">Back to the start</Link>
        </p>
      </div>
    );
  }
}
