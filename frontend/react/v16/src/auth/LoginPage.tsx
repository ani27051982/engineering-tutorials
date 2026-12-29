/**
 * Hooks-based sign-in page that validates the form, calls an injectable auth
 * service, stores the user in the session and redirects.
 *
 * @author Animesh Kumar Dubey
 */
import React, { useEffect, useRef, useState, type FormEvent } from 'react';
import { useHistory } from 'react-router-dom';
import { hasErrors, validateLogin, type LoginErrors } from '../logic/auth';
import { authService as defaultAuthService, type AuthService } from './authService';
import { useSession } from './session';

const NO_ERRORS: LoginErrors = { email: null, password: null };

/** Props exist only so tests can inject a fake service; the app uses the default. */
export interface LoginPageProps {
  authService?: AuthService;
}

/**
 * The sign-in form: validate locally, ask the auth service, store the user
 * in the session context and go to the dashboard.
 *
 * Hooks (React 16.8): the component is a plain function; `useState` holds
 * each field. The ids are written by hand ("login-email"), fine for a form
 * that appears once per page (React 18 adds `useId`).
 */
export function LoginPage({ authService = defaultAuthService }: LoginPageProps) {
  const history = useHistory(); // React Router 5.1+ hook (v6: useNavigate)
  const session = useSession();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [errors, setErrors] = useState<LoginErrors>(NO_ERRORS);
  const [serverError, setServerError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  // Is this page still on screen? The answer below may arrive after it was left.
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  async function onSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const found = validateLogin({ email, password });
    // Inside a React event handler: these two updates are batched (one render).
    setErrors(found);
    setServerError(null);
    if (hasErrors(found)) return;
    setPending(true);
    // null means "wrong password"; undefined means the request itself failed.
    const user = await authService.signIn(email, password).catch(() => undefined);
    // The visitor went elsewhere: do not sign them in or pull them to /dashboard.
    if (!mounted.current) return;
    // After an `await` we are outside React's event handler, so React 16
    // renders once per setState below (React 18 batches them).
    setPending(false);
    if (!user) {
      setServerError(user === null ? 'Invalid email or password' : 'Could not sign in. Try again.');
      return;
    }
    session.signIn(user);
    history.push('/dashboard');
  }

  return (
    <>
      <h1>Sign in</h1>
      <p className="muted">
        Demo account: <code>demo@example.com</code> / <code>Passw0rd!</code>
      </p>
      {/* noValidate: the app validates (with the shared rules), not the browser. */}
      <form className="login" noValidate onSubmit={onSubmit}>
        <label htmlFor="login-email">Email</label>
        <input
          id="login-email"
          type="email"
          autoComplete="username"
          value={email}
          onChange={(e) => setEmail(e.target.value)}
          aria-invalid={errors.email !== null}
          aria-describedby={errors.email ? 'login-email-error' : undefined}
        />
        {errors.email && (
          <p id="login-email-error" className="field-error" data-testid="email-error">
            {errors.email}
          </p>
        )}
        <label htmlFor="login-password">Password</label>
        <input
          id="login-password"
          type="password"
          autoComplete="current-password"
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          aria-invalid={errors.password !== null}
          aria-describedby={errors.password ? 'login-password-error' : undefined}
        />
        {errors.password && (
          <p id="login-password-error" className="field-error" data-testid="password-error">
            {errors.password}
          </p>
        )}
        {serverError && <p role="alert">{serverError}</p>}
        <button type="submit" disabled={pending}>
          Sign in
        </button>
      </form>
    </>
  );
}
