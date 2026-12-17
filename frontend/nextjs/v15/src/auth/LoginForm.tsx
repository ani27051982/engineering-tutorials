/**
 * Client sign-in form using React 19's useActionState with a Server Action,
 * uncontrolled inputs and browser-side validation first.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { FormEvent, useActionState, useState } from 'react';
import { LoginErrors, hasErrors, validateLogin } from '@/logic/auth';
import type { SignInState } from './actions';

const NO_ERRORS: LoginErrors = { email: null, password: null };
const INITIAL_STATE: SignInState = { email: '', error: null, fieldErrors: null };

/** Props: the Server Action to run, passed down from the Server Component page. */
export interface LoginFormProps {
  action: (state: SignInState, formData: FormData) => Promise<SignInState>;
}

/**
 * The sign-in form, driven by a Server Action through React 19's
 * useActionState (the stable successor of useFormState). It returns the
 * action's latest state, the function to use as the form's action, and
 * isPending, so the button needs no separate useFormStatus.
 *
 * The inputs are uncontrolled: after an action React 19 resets the form, and
 * the email comes back through `defaultValue={state.email}`.
 *
 * Validation runs in the browser first: onSubmit runs before React starts
 * the action, and preventDefault() there stops it, so an invalid email never
 * reaches the server. Without JavaScript the action validates by itself.
 */
export function LoginForm({ action }: LoginFormProps) {
  const [state, formAction, isPending] = useActionState(action, INITIAL_STATE);
  const [clientErrors, setClientErrors] = useState<LoginErrors>(NO_ERRORS);

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    const data = new FormData(event.currentTarget);
    const found = validateLogin({ email: String(data.get('email') ?? ''), password: String(data.get('password') ?? '') });
    setClientErrors(found);
    if (hasErrors(found)) event.preventDefault();
  }

  // Browser errors win; server field errors only appear for no-JS submits.
  const errors = hasErrors(clientErrors) ? clientErrors : state.fieldErrors ?? NO_ERRORS;
  const failure = hasErrors(clientErrors) ? null : state.error;

  return (
    <form className="stack" action={formAction} onSubmit={handleSubmit} noValidate>
      <div className="field">
        <label htmlFor="login-email">Email</label>
        <input
          id="login-email"
          type="email"
          name="email"
          autoComplete="username"
          defaultValue={state.email}
          aria-invalid={errors.email ? true : undefined}
          aria-describedby={errors.email ? 'email-error' : undefined}
        />
        {errors.email && (
          <span id="email-error" data-testid="email-error" className="error">
            {errors.email}
          </span>
        )}
      </div>
      <div className="field">
        <label htmlFor="login-password">Password</label>
        <input
          id="login-password"
          type="password"
          name="password"
          autoComplete="current-password"
          aria-invalid={errors.password ? true : undefined}
          aria-describedby={errors.password ? 'password-error' : undefined}
        />
        {errors.password && (
          <span id="password-error" data-testid="password-error" className="error">
            {errors.password}
          </span>
        )}
      </div>
      {failure && <p role="alert">{failure}</p>}
      <button type="submit" disabled={isPending} aria-busy={isPending || undefined}>
        Sign in
      </button>
    </form>
  );
}
