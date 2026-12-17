/**
 * Demo nesting a second React root to show stopPropagation now stops native and
 * outer listeners with root-container event delegation.
 *
 * @author Animesh Kumar Dubey
 */
import { useEffect, useRef, useState } from 'react';
import ReactDOM from 'react-dom';

/** The second React app, rendered into its own root inside the first one. */
function InnerApp({ stop, onLog }: { stop: boolean; onLog: (line: string) => void }) {
  return (
    <button
      type="button"
      onClick={(e) => {
        onLog('inner root: button onClick');
        if (stop) e.stopPropagation();
      }}
    >
      Click the inner app
    </button>
  );
}

/**
 * Event delegation moved from `document` to the root container.
 *
 * Up to React 16 every root shared one listener on `document`. By the time
 * React ran your `onClick`, the native event had already bubbled through
 * every element, so `e.stopPropagation()` could not stop a plain DOM
 * listener (or another React app) higher up. React 17 listens on each
 * root's container, so stopping propagation in the inner app really stops
 * it: neither the wrapper's native listener nor the outer app hear the click.
 */
export function EventDelegationDemo() {
  const [stop, setStop] = useState(true);
  const [log, setLog] = useState<string[]>([]);
  const wrapper = useRef<HTMLDivElement>(null);
  const host = useRef<HTMLDivElement>(null);

  // A non-React listener, like a "click outside to close" handler from a
  // third-party widget. The capture listener clears the log at the start of
  // each click.
  useEffect(() => {
    const el = wrapper.current!;
    const reset = () => setLog([]);
    const native = () => setLog((l) => [...l, 'native listener on the wrapper']);
    el.addEventListener('click', reset, true);
    el.addEventListener('click', native);
    return () => {
      el.removeEventListener('click', reset, true);
      el.removeEventListener('click', native);
    };
  }, []);

  // A second React root, like a widget built by another team.
  useEffect(() => {
    ReactDOM.render(<InnerApp stop={stop} onLog={(line) => setLog((l) => [...l, line])} />, host.current);
  }, [stop]);
  useEffect(() => {
    const el = host.current!;
    return () => {
      ReactDOM.unmountComponentAtNode(el);
    };
  }, []);

  return (
    <>
      <label>
        <input type="checkbox" checked={stop} onChange={(e) => setStop(e.target.checked)} /> Inner app calls
        stopPropagation
      </label>
      {/* The outer React app's own handler on the same wrapper. */}
      <div ref={wrapper} onClick={() => setLog((l) => [...l, 'outer root: onClick'])}>
        <div ref={host} />
      </div>
      <ol data-testid="delegation-log">
        {log.map((line, i) => (
          <li key={i}>{line}</li>
        ))}
      </ol>
    </>
  );
}
