/**
 * Demo that renders a sample list into its own React root and prints the clean
 * React 15 DOM markup.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component } from 'react';
import ReactDOM from 'react-dom';

/** The little tree whose DOM output the demo shows. */
class Sample extends Component<{}, {}> {
  render() {
    return (
      <ul className="sample">
        <li>One</li>
        <li>Two</li>
      </ul>
    );
  }
}

/**
 * React 15.0: the DOM React writes.
 *
 * React 0.14 built an HTML string and put `data-reactid=".0.1"` on every
 * element so it could find nodes again. React 15 creates nodes with
 * `document.createElement` and keeps references to them, so client-rendered
 * markup is clean: only the root element carries an (empty) `data-reactroot`.
 *
 * The demo mounts `<Sample />` into its own container (a second React root,
 * made with ReactDOM.render in componentDidMount) and prints the markup.
 */
export class DomOutputDemo extends Component<{}, { markup: string }> {
  state = { markup: '' };
  private host: HTMLDivElement | null = null;

  componentDidMount() {
    if (!this.host) return;
    ReactDOM.render(<Sample />, this.host);
    const markup = this.host.innerHTML;
    this.setState(() => ({ markup }));
  }

  componentWillUnmount() {
    // A root we created ourselves must be unmounted by us too.
    if (this.host) ReactDOM.unmountComponentAtNode(this.host);
  }

  render() {
    return (
      <div>
        <div ref={(el) => (this.host = el)} />
        <p>The element above, as React 15 wrote it:</p>
        <pre data-testid="dom-markup">{this.state.markup}</pre>
        <p className="muted">
          React 0.14 would have written <code>&lt;ul data-reactid=".0"&gt;&lt;li data-reactid=".0.0"&gt;…</code>
        </p>
      </div>
    );
  }
}
