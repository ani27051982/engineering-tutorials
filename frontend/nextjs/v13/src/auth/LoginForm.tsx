/**
 * Client sign-in form that validates email and password in the browser, POSTs
 * them to /api/login and navigates to the dashboard on success.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { FormEvent, useState } from 'react';
import { LoginErrors, hasErrors, validateLogin } from '@/logic/auth';
import { useHydrated } from '@/layout/useHydrated';
import { AFTER_LOGIN_PATH } from './constants';
import { hardNavigate } from './navigation';

const NO_ERRORS: LoginErrors = { email: null, password: null };

/**
 * The sign-in form. It validates in the browser first (instant feedback, no
 * request for a malformed email), then POSTs to the /api/login route handler. The
 * password check and the cookie happen on the server; this component never
 * sees the session token, because the cookie is httpOnly.
 */
export function LoginForm() {
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [errors, setErrors] = useState<LoginErrors>(NO_ERRORS);
  const [failure, setFailure] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  // Until hydration a click would submit the form natively (a GET with the
  // password in the URL), and typed text would never reach React's state (and
  // is wiped by the next render), so the fields and the button start disabled.
  const hydrated = useHydrated();

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const found = validateLogin({ email, password });
    setErrors(found);
    setFailure(null);
    if (hasErrors(found)) return;

    setPending(true);
    try {
      const response = await fetch('/api/login', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ email, password }),
      });
      if (response.ok) {
        hardNavigate(AFTER_LOGIN_PATH);
        return;
      }
      setFailure(response.status === 401 ? 'Invalid email or password' : 'Could not sign in. Try again.');
    } catch {
      setFailure('Could not sign in. Try again.');
    }
    setPending(false);
  }

  return (
    <form className="stack" onSubmit={handleSubmit} noValidate>
      <div className="field">
        <label htmlFor="login-email">Email</label>
        <input
          id="login-email"
          type="email"
          name="email"
          disabled={!hydrated}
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
          disabled={!hydrated}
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
      <button type="submit" disabled={!hydrated || pending}>
        Sign in
      </button>
    </form>
  );
}
