/**
 * Server Component demo listing the visit and sign-in events that after()
 * logged once earlier responses were sent.
 *
 * @author Animesh Kumar Dubey
 */
import { recentEvents } from './server-log';

/**
 * Shows the events that after() recorded once earlier responses had been
 * sent: each visit to this page and each successful sign-in. Your current
 * visit appears on the next load, because it is logged after this response.
 */
export function AfterDemo() {
  const events = recentEvents();
  return (
    <div data-testid="whatsnew-demo" className="card">
      {events.length === 0 ? (
        <p data-testid="after-empty">Nothing logged yet: reload the page or sign in.</p>
      ) : (
        <ol data-testid="after-events">
          {events.map((e, i) => (
            <li key={`${e.at}-${i}`}>
              {e.kind} at {e.at}
            </li>
          ))}
        </ol>
      )}
    </div>
  );
}
