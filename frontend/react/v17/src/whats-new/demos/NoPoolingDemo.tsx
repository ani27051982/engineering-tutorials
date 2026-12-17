/**
 * Demo that reads a change event's target value in a timeout, which works now
 * that React 17 dropped event pooling.
 *
 * @author Animesh Kumar Dubey
 */
import { useEffect, useRef, useState, type ChangeEvent } from 'react';

/**
 * No more event pooling. React 16 reused one SyntheticEvent object for
 * every event and wiped its fields after your handler returned, so reading
 * `e.target` later (in a timeout, a promise, a state updater) gave `null`
 * unless you called `e.persist()`. React 17 dropped pooling: the event is
 * an ordinary object you can keep. (`e.persist()` still exists and does
 * nothing.)
 */
export function NoPoolingDemo() {
  const [echo, setEcho] = useState('');
  const timers = useRef<ReturnType<typeof setTimeout>[]>([]);
  // Cancel pending timers on unmount, or they would set state on a dead component.
  useEffect(() => {
    const pending = timers.current;
    return () => pending.forEach(clearTimeout);
  }, []);

  function onChange(e: ChangeEvent<HTMLInputElement>) {
    // Read the event asynchronously, which React 16 would have broken.
    timers.current.push(setTimeout(() => setEcho(e.target.value), 50));
  }
  return (
    <>
      <label>
        Type something
        <input onChange={onChange} />
      </label>
      <p>
        Read 50 ms later from the same event object: <strong data-testid="pooling-echo">{echo}</strong>
      </p>
    </>
  );
}
