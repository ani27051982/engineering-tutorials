/**
 * Demo rendering two labelled name fields whose input ids come from useId and
 * are displayed.
 *
 * @author Animesh Kumar Dubey
 */
import { useId } from 'react';

/** One labelled field; its ids come from useId, so any number can coexist. */
function NameField({ label }: { label: string }) {
  const id = useId();
  return (
    <div>
      <label htmlFor={id}>{label}</label> <input id={id} />{' '}
      <code className="muted" data-testid="useid-value">
        id = {id}
      </code>
    </div>
  );
}

/**
 * `useId`: unique, stable ids for accessibility attributes. Two copies of
 * the same component get different ids, and the ids match between server
 * and client rendering (a module-level counter would not).
 */
export function UseIdDemo() {
  return (
    <>
      <NameField label="First name" />
      <NameField label="Last name" />
    </>
  );
}
