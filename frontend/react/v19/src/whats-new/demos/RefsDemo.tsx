/**
 * Demo of ref passed as a plain prop to a function component and a callback ref
 * returning a cleanup function, with a log.
 *
 * @author Animesh Kumar Dubey
 */
import { useCallback, useRef, useState, type Ref } from 'react';

/** `ref` is a plain prop now: no forwardRef wrapper. */
export function NameInput({ label, ref }: { label: string; ref?: Ref<HTMLInputElement> }) {
  return (
    <label>
      {label} <input ref={ref} />
    </label>
  );
}

/**
 * Two ref changes in React 19.
 *
 * 1. Function components receive `ref` as a prop (`NameInput` above).
 * 2. A callback ref may return a cleanup function, called when the element
 *    is removed (before 19 React called the callback again with `null`).
 *    Handy for observers and listeners tied to one DOM node.
 *
 * In development, StrictMode (19) also attaches → cleans up → re-attaches
 * every ref once on mount, so the log starts with three lines there.
 */
export function RefsDemo() {
  const input = useRef<HTMLInputElement>(null);
  const [mounted, setMounted] = useState(true);
  const [log, setLog] = useState<string[]>([]);
  // Stable callback: an inline arrow would be a *new* ref on every render,
  // so React would run the cleanup and attach again each time (and setting
  // state in it would loop forever).
  const boxRef = useCallback((node: HTMLDivElement) => {
    setLog((l) => [...l, `attached to <${node.tagName.toLowerCase()}>`]);
    return () => setLog((l) => [...l, 'cleanup ran']);
  }, []);
  return (
    <>
      <NameInput label="Name" ref={input} />{' '}
      <button type="button" onClick={() => input.current?.focus()}>
        Focus through the ref prop
      </button>
      <p>
        <button type="button" onClick={() => setMounted((m) => !m)}>
          {mounted ? 'Remove the box' : 'Add the box back'}
        </button>
      </p>
      {mounted && (
        <div className="demo" ref={boxRef}>
          A box with a callback ref
        </div>
      )}
      <ol data-testid="ref-log">
        {log.map((line, i) => (
          <li key={i}>{line}</li>
        ))}
      </ol>
    </>
  );
}
