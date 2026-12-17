/**
 * Demo with a next/form Form that submits a name to /whats-new and greets it
 * from the awaited searchParams.
 *
 * @author Animesh Kumar Dubey
 */
import Form from 'next/form';

/** Props: the `name` search param, already awaited by the page. */
export interface GreetingDemoProps {
  name: string | undefined;
}

/**
 * Two 15 features in one box. The page awaits its `searchParams` Promise
 * (async request APIs) and passes `name` here. The next/form <Form> submits
 * as a GET to /whats-new?name=…, as a client-side navigation when
 * JavaScript is running and a plain form post when it is not.
 */
export function GreetingDemo({ name }: GreetingDemoProps) {
  const trimmed = name?.trim();
  return (
    <div data-testid="whatsnew-demo" className="card">
      <Form action="/whats-new" className="row">
        <label>
          Your name <input name="name" defaultValue={trimmed ?? ''} />
        </label>
        <button type="submit">Greet me</button>
      </Form>
      <p data-testid="greeting">{trimmed ? `Hello, ${trimmed}! (read from await searchParams)` : 'Nobody greeted yet.'}</p>
    </div>
  );
}
