/**
 * Demo rendering a dashed SVG circle with camelCase attributes and listing the
 * attribute names React wrote to the DOM.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component } from 'react';

/**
 * React 15.0: full SVG support.
 *
 * React 0.14 only passed a whitelisted set of SVG attributes to the DOM and
 * silently dropped the rest. React 15 supports every attribute that
 * browsers recognise; you write them camelCased (`strokeDasharray`) and
 * React writes the real name (`stroke-dasharray`). The list under the
 * picture is read back from the DOM.
 */
export class SvgDemo extends Component<{}, { attributes: string[] }> {
  state = { attributes: [] as string[] };
  private circle: SVGCircleElement | null = null;

  componentDidMount() {
    if (!this.circle) return;
    const attributes = Array.from(this.circle.attributes).map((a) => `${a.name}="${a.value}"`);
    this.setState(() => ({ attributes }));
  }

  render() {
    return (
      <div>
        <svg width="120" height="80" viewBox="0 0 120 80" role="img" aria-label="A dashed circle">
          <circle
            ref={(el) => (this.circle = el)}
            data-testid="svg-circle"
            cx="60"
            cy="40"
            r="30"
            fill="#2563eb"
            fillOpacity={0.3}
            stroke="#2563eb"
            strokeWidth={3}
            strokeDasharray="6 4"
          />
          <text x="60" y="44" textAnchor="middle" fontSize="12">
            SVG
          </text>
        </svg>
        <pre data-testid="svg-attributes">{this.state.attributes.join('\n')}</pre>
      </div>
    );
  }
}
