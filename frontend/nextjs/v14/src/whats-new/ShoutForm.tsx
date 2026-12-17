/**
 * Client form demo using useFormState with the shout Server Action and showing
 * the uppercased result or an error.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { useFormState } from 'react-dom';
import { SubmitButton } from '@/auth/SubmitButton';
import type { ShoutState } from './actions';

const INITIAL: ShoutState = { message: null, error: null };

/**
 * useFormState + useFormStatus: the action's return value becomes state
 * here, and the button (SubmitButton) knows when the action is running.
 */
export function ShoutForm({ action }: { action: (state: ShoutState, formData: FormData) => Promise<ShoutState> }) {
  const [state, formAction] = useFormState(action, INITIAL);
  return (
    <form action={formAction} data-testid="whatsnew-demo" className="card">
      <label>
        Something to shout <input name="text" />
      </label>{' '}
      <SubmitButton>Shout on the server</SubmitButton>
      {state.message && <p data-testid="shout-result">{state.message}</p>}
      {state.error && <p className="error">{state.error}</p>}
    </form>
  );
}
