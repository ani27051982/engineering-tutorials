import { serverStartedAt } from '@/server/started';

/** Shows the start time that src/instrumentation.ts recorded in register(). */
export function InstrumentationDemo() {
  const started = serverStartedAt();
  return (
    <div data-testid="whatsnew-demo" className="card">
      <p data-testid="server-started">
        {started ? `This server started at ${started} (recorded by register()).` : 'register() has not run in this process.'}
      </p>
    </div>
  );
}
