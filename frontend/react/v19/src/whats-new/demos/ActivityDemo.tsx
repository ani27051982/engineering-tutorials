/**
 * Demo of the Activity component hiding a counter tab without unmounting it, so
 * its count survives tab switches.
 *
 * @author Animesh Kumar Dubey
 */
import { Activity, useState } from 'react';

function Counter() {
  const [count, setCount] = useState(0);
  return (
    <button type="button" onClick={() => setCount((c) => c + 1)}>
      Hidden-tab counter: <span data-testid="activity-count">{count}</span>
    </button>
  );
}

/**
 * `<Activity>` (React 19.2): hide part of the UI without unmounting it.
 * `mode="hidden"` hides the children (display: none), unmounts their
 * effects and lowers their priority, but keeps their state, so switching
 * back is instant and nothing is lost. `{show && <Counter />}` would reset it.
 */
export function ActivityDemo() {
  const [tab, setTab] = useState<'counter' | 'other'>('counter');
  return (
    <>
      <div role="group" aria-label="Activity tabs">
        <button type="button" aria-pressed={tab === 'counter'} onClick={() => setTab('counter')}>
          Counter tab
        </button>
        <button type="button" aria-pressed={tab === 'other'} onClick={() => setTab('other')}>
          Other tab
        </button>
      </div>
      <Activity mode={tab === 'counter' ? 'visible' : 'hidden'}>
        <Counter />
      </Activity>
      {tab === 'other' && <p>The counter is hidden, not unmounted.</p>}
    </>
  );
}
