/**
 * React 18 demo using useTransition to filter five thousand numbers while
 * keeping the input responsive, with useId for the label.
 *
 * @author Animesh Kumar Dubey
 */
import { useId, useMemo, useState, useTransition } from 'react';

const NUMBERS = Array.from({ length: 5000 }, (_, i) => i + 1);

/**
 * React 18 (supported from Next.js 12): `useTransition` marks the list update
 * as non-urgent, so the input shows each keystroke before React filters the
 * 5,000 numbers for the list; `isPending` is true until the deferred render finishes. `useId`
 * makes an id that matches between the server HTML and the browser.
 */
export function TransitionDemo() {
  const id = useId();
  const [text, setText] = useState('');
  const [filter, setFilter] = useState('');
  const [isPending, startTransition] = useTransition();
  const matches = useMemo(() => NUMBERS.filter((n) => String(n).includes(filter)), [filter]);

  return (
    <div data-testid="whatsnew-demo" className="card">
      <label htmlFor={id}>Numbers containing</label>{' '}
      <input
        id={id}
        value={text}
        onChange={(e) => {
          setText(e.target.value); // urgent: the input shows the keystroke at once
          startTransition(() => setFilter(e.target.value)); // can wait
        }}
      />
      <p data-testid="transition-count">
        {isPending ? 'Updating…' : `${matches.length} of ${NUMBERS.length} numbers match`}
      </p>
      <ul className="plain row">
        {matches.slice(0, 20).map((n) => (
          <li key={n}>{n}</li>
        ))}
      </ul>
    </div>
  );
}
