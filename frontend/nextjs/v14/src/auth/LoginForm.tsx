/**
 * Client sign-in form driven by a Server Action through useFormState,
 * validating in the browser first and showing server errors.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { FormEvent, useState } from 'react';
import { useFormState } from 'react-dom';
import { LoginErrors, hasErrors, validateLogin } from '@/logic/auth';
import type { SignInState } from './actions';
import { SubmitButton } from './SubmitButton';

const NO_ERRORS: LoginErrors = { email: null, password: null };
const INITIAL_STATE: SignInState = { error: null, fieldErrors: null };

/** Props: the Server Action to run, passed down from the Server Component page. */
export interface LoginFormProps {
  action: (state: SignInState, formData: FormData) => Promise<SignInState>;
}

/**
 * The sign-in form, driven by a Server Action. useFormState (react-dom, in
 * the React canary that Next.js 14 bundles) wraps the action: the form posts
 * to it and re-renders with whatever state it returns.
 *
 * Validation still runs in the browser first: onSubmit runs before React
 * starts the action, and preventDefault() there stops the action, so an
 * invalid email never reaches the server. Without JavaScript the form still
 * works; the action then validates and returns field errors itself.
 */
export function LoginForm({ action }: LoginFormProps) {
  const [state, formAction] = useFormState(action, INITIAL_STATE);
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [clientErrors, setClientErrors] = useState<LoginErrors>(NO_ERRORS);

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    // Read the fields, not the state: the form is usable before hydration, and
    // what was typed (or filled in by a password manager) by then never
    // reached React's state. Copy it there, or the next render would wipe it.
    const data = new FormData(event.currentTarget);
    const email = String(data.get('email') ?? '');
    const password = String(data.get('password') ?? '');
    setEmail(email);
    setPassword(password);
    const found = validateLogin({ email, password });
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
          value={email}
          onChange={(e) => setEmail(e.target.value)}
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
          value={password}
          onChange={(e) => setPassword(e.target.value)}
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
      <SubmitButton>Sign in</SubmitButton>
    </form>
  );
}
