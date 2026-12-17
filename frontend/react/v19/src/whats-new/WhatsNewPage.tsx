/**
 * React 19 what's-new page with demos of Actions, useOptimistic, use, context
 * providers, refs, metadata, Activity and useEffectEvent.
 *
 * @author Animesh Kumar Dubey
 */
import type { ReactNode } from 'react';
import { ActionsDemo } from './demos/ActionsDemo';
import { ActivityDemo } from './demos/ActivityDemo';
import { ContextDemo } from './demos/ContextDemo';
import { EffectEventDemo } from './demos/EffectEventDemo';
import { MetadataDemo } from './demos/MetadataDemo';
import { OptimisticDemo } from './demos/OptimisticDemo';
import { RefsDemo } from './demos/RefsDemo';
import { UsePromiseDemo } from './demos/UsePromiseDemo';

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
 * React 19.0 (December 2024) headline features, plus two from 19.2
 * (October 2025). Server Components and Server Actions are part of 19 too,
 * but need a framework (see the Next.js folders).
 */
export function WhatsNewPage() {
  return (
    <>
      <title>What's new · React 19 tutorial</title>
      <h1>What's new in React 19</h1>
      <p>
        React 19 is about <strong>Actions</strong>: async functions that React runs in a transition, with pending
        state, errors, optimistic updates and form handling built in. It also adds <code>use()</code>, makes{' '}
        <code>ref</code> a normal prop, and renders document metadata.
      </p>
      <Feature title="Actions: useActionState and useFormStatus (19.0)" demo={<ActionsDemo />}>
        <p>
          Pass an async function to <code>&lt;form action&gt;</code>. <code>useActionState</code> keeps its result
          and pending flag; <code>useFormStatus</code> lets a button inside the form read the status.
        </p>
      </Feature>
      <Feature title="useOptimistic (19.0)" demo={<OptimisticDemo />}>
        <p>Show the expected result immediately; React reverts it automatically when the action ends.</p>
      </Feature>
      <Feature title="use(promise) with Suspense (19.0)" demo={<UsePromiseDemo />}>
        <p>Read a promise during render; Suspense shows the fallback until it resolves.</p>
      </Feature>
      <Feature title="Context as a provider, use(Context) (19.0)" demo={<ContextDemo />}>
        <p>
          <code>&lt;MyContext value=...&gt;</code> replaces <code>&lt;MyContext.Provider&gt;</code>;{' '}
          <code>use(MyContext)</code> works inside conditions.
        </p>
      </Feature>
      <Feature title="ref as a prop, ref cleanup functions (19.0)" demo={<RefsDemo />}>
        <p>
          No more <code>forwardRef</code>, and callback refs can return a cleanup.
        </p>
      </Feature>
      <Feature title="Document metadata (19.0)" demo={<MetadataDemo />}>
        <p>
          <code>&lt;title&gt;</code> and <code>&lt;meta&gt;</code> rendered in components are hoisted to{' '}
          <code>&lt;head&gt;</code>.
        </p>
      </Feature>
      <Feature title="<Activity> (19.2)" demo={<ActivityDemo />}>
        <p>Hide UI while keeping its state.</p>
      </Feature>
      <Feature title="useEffectEvent (19.2)" demo={<EffectEventDemo />}>
        <p>Read the latest props and state inside an effect without making them dependencies.</p>
      </Feature>
    </>
  );
}
