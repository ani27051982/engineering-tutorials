/**
 * Demo of useEffectEvent letting an interval add the latest step value to a
 * total without restarting the timer.
 *
 * @author Animesh Kumar Dubey
 */
import { useEffect, useEffectEvent, useState } from 'react';

/**
 * `useEffectEvent` (React 19.2): split "what triggers the effect" from
 * "what it reads". The interval below restarts only when `running`
 * changes; the tick handler always sees the latest `step` without being a
 * dependency. Before, you either listed `step` (restarting the timer on
 * every change) or silenced the lint rule.
 */
export function EffectEventDemo({ intervalMs = 1000 }: { intervalMs?: number }) {
  const [running, setRunning] = useState(false);
  const [step, setStep] = useState(1);
  const [total, setTotal] = useState(0);

  const onTick = useEffectEvent(() => setTotal((t) => t + step));

  useEffect(() => {
    if (!running) return undefined;
    const id = setInterval(() => onTick(), intervalMs);
    return () => clearInterval(id);
  }, [running, intervalMs]);

  return (
    <>
      <button type="button" onClick={() => setRunning((r) => !r)}>
        {running ? 'Stop' : 'Start'} the timer
      </button>{' '}
      <label>
        Step <input type="number" value={step} onChange={(e) => setStep(Number(e.target.value))} />
      </label>
      <p>
        Total: <strong data-testid="effect-event-total">{total}</strong>
      </p>
    </>
  );
}
