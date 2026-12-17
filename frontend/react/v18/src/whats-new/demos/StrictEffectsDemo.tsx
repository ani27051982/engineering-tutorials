/**
 * Demo that mounts a probe inside StrictMode and logs its effect setup and
 * cleanup running twice in development.
 *
 * @author Animesh Kumar Dubey
 */
import { StrictMode, useEffect, useState } from 'react';

function Probe({ onLog }: { onLog: (line: string) => void }) {
  useEffect(() => {
    onLog('effect set up');
    return () => onLog('effect cleaned up');
  }, [onLog]);
  return <p className="muted">I am mounted.</p>;
}

/**
 * StrictMode's new check in 18: in development, React mounts each component,
 * immediately unmounts it and mounts it again, so you see
 * "set up → cleaned up → set up". An effect with a correct cleanup behaves
 * the same either way; one without (a subscription, a timer, a fetch that
 * sets state) shows its bug now instead of in production. Production
 * builds run the effect once, so the log on a deployed site shows one line.
 */
export function StrictEffectsDemo() {
  const [mounted, setMounted] = useState(false);
  const [log, setLog] = useState<string[]>([]);
  // Stable callback: a new function each render would re-run the effect.
  const [onLog] = useState(() => (line: string) => setLog((l) => [...l, line]));
  return (
    <>
      <button
        type="button"
        onClick={() => {
          if (!mounted) setLog([]);
          setMounted((m) => !m);
        }}
      >
        {mounted ? 'Unmount the probe' : 'Mount the probe'}
      </button>
      <StrictMode>{mounted && <Probe onLog={onLog} />}</StrictMode>
      <ol data-testid="strict-log">
        {log.map((line, i) => (
          <li key={i}>{line}</li>
        ))}
      </ol>
    </>
  );
}
