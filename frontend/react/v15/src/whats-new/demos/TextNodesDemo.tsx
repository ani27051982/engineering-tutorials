/**
 * Demo that inspects a paragraph's markup to show React 15 renders text as
 * comment-delimited nodes without extra spans.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component } from 'react';

/**
 * React 15.0: no more extra `<span>`s.
 *
 * In React 0.14, `<p>Hello, {name}!</p>` rendered three `<span>`s, one per
 * text piece, so React could update each piece. React 15 renders plain text
 * nodes, delimited by HTML comments (`<!-- react-text: 3 -->`) that it uses
 * to find them again. CSS like `p > span` no longer matches by accident.
 */
export class TextNodesDemo extends Component<{}, { count: number; markup: string; spans: number }> {
  state = { count: 1, markup: '', spans: 0 };
  private paragraph: HTMLParagraphElement | null = null;

  componentDidMount() {
    this.inspect();
  }

  componentDidUpdate(_prevProps: {}, prevState: { count: number }) {
    if (prevState.count !== this.state.count) this.inspect();
  }

  inspect() {
    const p = this.paragraph;
    if (!p) return;
    const markup = p.innerHTML;
    const spans = p.querySelectorAll('span').length;
    this.setState(() => ({ markup, spans }));
  }

  render() {
    const name = 'Ada';
    return (
      <div>
        <p ref={(el) => (this.paragraph = el)} data-testid="text-sample">
          Hello, {name}! You have {this.state.count} messages.
        </p>
        <button type="button" onClick={() => this.setState((prev) => ({ count: prev.count + 1 }))}>
          One more message
        </button>
        <p>
          Spans inside the paragraph: <strong data-testid="span-count">{this.state.spans}</strong>
        </p>
        <pre data-testid="text-markup">{this.state.markup}</pre>
      </div>
    );
  }
}
