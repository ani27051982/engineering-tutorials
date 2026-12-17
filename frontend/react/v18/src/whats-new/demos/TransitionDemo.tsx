/**
 * Demo of tabs switched inside startTransition, with an artificially slow Posts
 * tab and an isPending loading note.
 *
 * @author Animesh Kumar Dubey
 */
import { useState, useTransition } from 'react';

/** Props for {@link TransitionDemo}. */
export interface TransitionDemoProps {
  /** Artificial work per row, to make the transition visible. Tests pass 0. */
  rowDelayMs?: number;
}

const TABS = ['About', 'Posts', 'Contact'] as const;
type Tab = (typeof TABS)[number];

function SlowPosts({ rowDelayMs }: { rowDelayMs: number }) {
  const rows = [];
  for (let i = 1; i <= 100; i++) {
    const end = performance.now() + rowDelayMs;
    while (performance.now() < end) {
      // Busy-wait to simulate an expensive component.
    }
    rows.push(<li key={i}>Post #{i}</li>);
  }
  return <ul data-testid="transition-posts">{rows}</ul>;
}

/**
 * `useTransition`: mark a state update as non-urgent. The click on a slow tab
 * starts rendering it in the background; the old tab stays interactive and
 * `isPending` lets you show that something is on its way. Click "Posts" and
 * then quickly "Contact": React abandons the half-done Posts render.
 */
export function TransitionDemo({ rowDelayMs = 3 }: TransitionDemoProps) {
  const [tab, setTab] = useState<Tab>('About');
  const [isPending, startTransition] = useTransition();
  return (
    <>
      <div role="group" aria-label="Tabs">
        {TABS.map((t) => (
          <button key={t} type="button" aria-pressed={tab === t} onClick={() => startTransition(() => setTab(t))}>
            {t}
          </button>
        ))}
        {isPending && <span className="muted"> Loading…</span>}
      </div>
      {tab === 'About' && <p>About: a small tab that renders instantly.</p>}
      {tab === 'Posts' && <SlowPosts rowDelayMs={rowDelayMs} />}
      {tab === 'Contact' && <p>Contact: another fast tab.</p>}
    </>
  );
}
