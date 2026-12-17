/**
 * Demo showing compiled output of the new JSX transform and calling jsx from
 * react/jsx-runtime by hand.
 *
 * @author Animesh Kumar Dubey
 */
import { useState } from 'react';
// The function the compiler now calls for every JSX tag. You never import it
// yourself in real code; it is imported here only to show it working.
import { jsx } from 'react/jsx-runtime';

const COMPILED = `// You write (no React import needed):
const el = <strong className="hi">Hello</strong>;

// React 16 compiler output: needs React in scope
const el = React.createElement('strong', { className: 'hi' }, 'Hello');

// React 17 compiler output: imports its own helper
import { jsx as _jsx } from 'react/jsx-runtime';
const el = _jsx('strong', { className: 'hi', children: 'Hello' });`;

/**
 * The new JSX transform. Compilers (Babel 7.9+, TypeScript 4.1+, esbuild)
 * turn JSX into calls to `jsx()` from `react/jsx-runtime`, imported
 * automatically. Files no longer need `import React from 'react'` just for
 * JSX (this file has none), and `children` travels inside props.
 */
export function JsxTransformDemo() {
  const [built, setBuilt] = useState(false);
  return (
    <>
      <pre>{COMPILED}</pre>
      <button type="button" onClick={() => setBuilt(true)}>
        Call jsx() by hand
      </button>{' '}
      {built && (
        <span data-testid="jsx-output">{jsx('strong', { className: 'hi', children: 'Built with jsx() from react/jsx-runtime' })}</span>
      )}
    </>
  );
}
