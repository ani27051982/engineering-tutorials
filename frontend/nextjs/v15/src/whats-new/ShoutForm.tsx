/**
 * Client form demo using React 19's useActionState with the shout Server Action
 * and showing the uppercased result or an error.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { useActionState } from 'react';
import type { ShoutState } from './actions';

const INITIAL: ShoutState = { message: null, error: null };

/** Props: the Server Action to call. */
export interface ShoutFormProps {
  action: (state: ShoutState, formData: FormData) => Promise<ShoutState>;
}

/**
 * React 19's useActionState: the action's return value becomes state, and
 * the third value, isPending, replaces a separate useFormStatus button.
 * It is imported from 'react' (useFormState came from 'react-dom').
 */
export function ShoutForm({ action }: ShoutFormProps) {
  const [state, formAction, isPending] = useActionState(action, INITIAL);
  return (
    <form action={formAction} data-testid="whatsnew-demo" className="card">
      <label>
        Something to shout <input name="text" />
      </label>{' '}
      <button type="submit" disabled={isPending}>
        {isPending ? 'Shouting…' : 'Shout on the server'}
      </button>
      {state.message && <p data-testid="shout-result">{state.message}</p>}
      {state.error && <p className="error">{state.error}</p>}
    </form>
  );
}
