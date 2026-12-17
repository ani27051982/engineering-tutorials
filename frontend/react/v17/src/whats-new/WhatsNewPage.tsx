/**
 * React 17 what's-new page with demos of the JSX transform, root event
 * delegation, no event pooling and effect cleanup timing.
 *
 * @author Animesh Kumar Dubey
 */
import type { ReactNode } from 'react';
import { EffectTimingDemo } from './demos/EffectTimingDemo';
import { EventDelegationDemo } from './demos/EventDelegationDemo';
import { JsxTransformDemo } from './demos/JsxTransformDemo';
import { NoPoolingDemo } from './demos/NoPoolingDemo';

/** One feature: a title, why it matters, and a live demo. */
function Feature({ title, children, demo }: { title: string; children: ReactNode; demo: ReactNode }) {
  return (
    <section className="demo" data-testid="whatsnew-demo" aria-label={title}>
      <h2>{title}</h2>
      {children}
      {demo}
    </section>
  );
}

/**
 * React 17.0 (October 2020) added no new developer-facing APIs. It is the
 * "stepping stone" release: it changes how React attaches to the page so
 * that future upgrades can be gradual, and cleans up long-standing quirks.
 */
export function WhatsNewPage() {
  return (
    <>
      <h1>What's new in React 17</h1>
      <p>
        React 17 has <strong>no new features</strong> for app code. It makes it safe to run two React versions on one
        page (so a large app can upgrade one part at a time), and it fixes behaviour that surprised people. The
        demos below show each change.
      </p>
      <Feature title="The new JSX transform" demo={<JsxTransformDemo />}>
        <p>
          JSX compiles to <code>jsx()</code> from <code>react/jsx-runtime</code>, imported automatically. No more{' '}
          <code>import React from 'react'</code> in every file. (Also back-ported to 16.14, 15.7 and 0.14.10.)
        </p>
      </Feature>
      <Feature title="Events are delegated to the root container" demo={<EventDelegationDemo />}>
        <p>
          React now listens on the element you render into, not on <code>document</code>, so{' '}
          <code>stopPropagation()</code> works between nested React apps and towards non-React listeners.
        </p>
      </Feature>
      <Feature title="No event pooling" demo={<NoPoolingDemo />}>
        <p>Event objects are no longer recycled; reading one asynchronously just works.</p>
      </Feature>
      <Feature title="Effect cleanup runs asynchronously" demo={<EffectTimingDemo />}>
        <p>
          <code>useEffect</code> cleanups run after the screen updates, and every cleanup runs before any new effect.
        </p>
      </Feature>
      <h2>Smaller changes</h2>
      <ul>
        <li>
          <code>onScroll</code> no longer bubbles; <code>onFocus</code>/<code>onBlur</code> use the native{' '}
          <code>focusin</code>/<code>focusout</code> events.
        </li>
        <li>
          Returning <code>undefined</code> from a <code>forwardRef</code> or <code>memo</code> component is now an
          error, as it already was for other components.
        </li>
        <li>Component stacks in warnings now look like native JavaScript stack traces.</li>
      </ul>
    </>
  );
}
