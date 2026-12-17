/**
 * React 16 what's-new page with a section per feature from fragments to hooks,
 * each showing a live demo.
 *
 * @author Animesh Kumar Dubey
 */
import React, { type ReactNode } from 'react';
import { ContextDemo } from './demos/ContextDemo';
import { DerivedStateDemo } from './demos/DerivedStateDemo';
import { ErrorBoundaryDemo } from './demos/ErrorBoundaryDemo';
import { FragmentsDemo } from './demos/FragmentsDemo';
import { HooksDemo } from './demos/HooksDemo';
import { LazyDemo } from './demos/LazyDemo';
import { MemoDemo } from './demos/MemoDemo';
import { PortalDemo } from './demos/PortalDemo';
import { RefsDemo } from './demos/RefsDemo';

/** One feature: a title with the minor release that introduced it, a note and a live demo. */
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
 * React 16 spans two and a half years of minor releases, from 16.0
 * (September 2017, the Fiber rewrite) to 16.14 (October 2020). Each demo names
 * the minor version that introduced the feature.
 */
export function WhatsNewPage() {
  return (
    <>
      <h1>What's new in React 16</h1>
      <p>
        16.0 replaced React's core with <strong>Fiber</strong>, a reconciler that can split rendering into units of
        work. Most of what follows was built on it over the 16.x minor releases.
      </p>
      <Feature title="Fragments (16.0 arrays, 16.2 <>)" demo={<FragmentsDemo />}>
        <p>Return several siblings without a wrapper element.</p>
      </Feature>
      <Feature title="Error boundaries (16.0)" demo={<ErrorBoundaryDemo />}>
        <p>A class with getDerivedStateFromError/componentDidCatch catches render errors below it.</p>
      </Feature>
      <Feature title="Portals (16.0)" demo={<PortalDemo />}>
        <p>Render into another DOM node while staying in the React tree.</p>
      </Feature>
      <Feature title="createRef and forwardRef (16.3)" demo={<RefsDemo />}>
        <p>Object refs for classes, and passing a ref through a component to its DOM node.</p>
      </Feature>
      <Feature title="The new context API (16.3)" demo={<ContextDemo />}>
        <p>createContext with Provider/Consumer replaces the experimental legacy context.</p>
      </Feature>
      <Feature title="getDerivedStateFromProps (16.3)" demo={<DerivedStateDemo />}>
        <p>The safe replacement for componentWillReceiveProps (now UNSAFE_ prefixed).</p>
      </Feature>
      <Feature title="React.memo (16.6)" demo={<MemoDemo />}>
        <p>Skip re-rendering a function component when its props did not change.</p>
      </Feature>
      <Feature title="React.lazy and Suspense (16.6)" demo={<LazyDemo />}>
        <p>Code splitting with a loading fallback.</p>
      </Feature>
      <Feature title="Hooks (16.8)" demo={<HooksDemo />}>
        <p>useState, useEffect, useContext, useReducer, useMemo, useCallback, useRef and custom hooks.</p>
      </Feature>
      <p className="muted">
        16.14 also back-ported the new JSX transform (the React 17 lesson). This folder keeps the classic runtime, as
        React 16 apps did.
      </p>
    </>
  );
}
