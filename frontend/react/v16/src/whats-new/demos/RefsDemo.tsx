/**
 * Demo of createRef in a class and a forwardRef input component that the parent
 * focuses through the ref.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component, createRef, forwardRef } from 'react';

/** forwardRef (16.3): passes the parent's ref through to the real <input>. */
export const FancyInput = forwardRef<HTMLInputElement, { label: string }>(function FancyInput({ label }, ref) {
  return (
    <label>
      {label} <input ref={ref} className="fancy" />
    </label>
  );
});

/**
 * createRef (16.3) and forwardRef (16.3).
 *
 * Before 16.3 refs were strings (`ref="input"`, now deprecated) or callbacks.
 * `createRef()` gives an object whose `.current` React fills in; it is the
 * class-component twin of `useRef`. `forwardRef` lets a component hand a ref
 * to one of its own DOM nodes, so the parent can focus it.
 */
export class RefsDemo extends Component {
  private input = createRef<HTMLInputElement>();

  private focus = () => this.input.current?.focus();

  render() {
    return (
      <>
        <FancyInput label="Fancy input" ref={this.input} />{' '}
        <button type="button" onClick={this.focus}>
          Focus it through the ref
        </button>
      </>
    );
  }
}
