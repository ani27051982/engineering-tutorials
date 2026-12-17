import type { ReactNode } from 'react';
import { useFormStatus } from 'react-dom';

/**
 * A submit button that knows whether its form is submitting.
 *
 * React 19's `useFormStatus` reads the status of the nearest parent
 * `<form>` whose `action` is running: no `pending` prop threaded down from
 * the form. It must be called from a component *inside* the form.
 */
export function SubmitButton({ children, pendingText }: { children: ReactNode; pendingText: string }) {
  const { pending } = useFormStatus();
  return (
    <>
      <button type="submit" disabled={pending}>
        {children}
      </button>
      {pending && <span className="muted">{pendingText}</span>}
    </>
  );
}
