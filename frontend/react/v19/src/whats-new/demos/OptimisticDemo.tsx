/**
 * Demo of a like button that increments optimistically with useOptimistic and
 * rolls back when the simulated server fails.
 *
 * @author Animesh Kumar Dubey
 */
import { startTransition, useOptimistic, useState } from 'react';

/**
 * `useOptimistic`: show the result of an action before the server confirms
 * it. The optimistic value lives only while the action runs; if the server
 * fails, it simply disappears and the real value shows again.
 */
export function OptimisticDemo({ delayMs = 400 }: { delayMs?: number }) {
  const [likes, setLikes] = useState(10);
  const [fail, setFail] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [optimisticLikes, addOptimisticLike] = useOptimistic(likes, (current, delta: number) => current + delta);

  function like() {
    // An action started from an event handler: wrap it in startTransition.
    startTransition(async () => {
      setError(null);
      addOptimisticLike(1);
      await new Promise((resolve) => setTimeout(resolve, delayMs));
      if (fail) {
        startTransition(() => setError('The server said no, so the like was rolled back'));
        return;
      }
      startTransition(() => setLikes((n) => n + 1));
    });
  }

  return (
    <>
      <button type="button" onClick={like}>
        Like (<span data-testid="optimistic-likes">{optimisticLikes}</span>)
      </button>{' '}
      <label>
        <input type="checkbox" checked={fail} onChange={(e) => setFail(e.target.checked)} /> Make the server fail
      </label>
      {error && <p className="field-error">{error}</p>}
    </>
  );
}
