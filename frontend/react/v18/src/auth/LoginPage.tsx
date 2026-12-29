/**
 * Sign-in page using useId for field ids, validating locally, calling the auth
 * service and signing in through the session store.
 *
 * @author Animesh Kumar Dubey
 */
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import { hasErrors, validateLogin, type LoginErrors } from '../logic/auth';
import { authService as defaultAuthService, type AuthService } from './authService';
import { sessionStore as defaultSessionStore, type SessionStore } from './sessionStore';

const NO_ERRORS: LoginErrors = { email: null, password: null };

/** Props exist only so tests can inject fakes; the app uses the defaults. */
export interface LoginPageProps {
  authService?: AuthService;
  sessionStore?: SessionStore;
}

/**
 * The sign-in form.
 *
 * React 18 idiom: `useId()` generates the ids that tie each `<label>` and
 * error message to its input. A hard-coded id ("email") breaks as soon as
 * the form renders twice on one page; a counter breaks server rendering
 * because server and client count differently. useId is stable on both.
 */
export function LoginPage({ authService = defaultAuthService, sessionStore = defaultSessionStore }: LoginPageProps) {
  const id = useId();
  const navigate = useNavigate();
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
    // Validate in the browser first: no point asking the server about "short".
    const found = validateLogin({ email, password });
    setErrors(found);
    setServerError(null);
    if (hasErrors(found)) return;
    setPending(true);
    // null means "wrong password"; undefined means the request itself failed.
    const user = await authService.signIn(email, password).catch(() => undefined);
    // The visitor went elsewhere: do not sign them in or pull them to /dashboard.
    if (!mounted.current) return;
    // Automatic batching: these updates run after an `await`, outside React's
    // event handler, yet React 18 still renders once for both of them.
    // React 17 rendered once per setState here.
    setPending(false);
    if (!user) {
      setServerError(user === null ? 'Invalid email or password' : 'Could not sign in. Try again.');
      return;
    }
    sessionStore.signIn(user);
    navigate('/dashboard');
  }

  const emailId = `${id}-email`;
  const passwordId = `${id}-password`;
  return (
    <>
      <h1>Sign in</h1>
      <p className="muted">
        Demo account: <code>demo@example.com</code> / <code>Passw0rd!</code>
      </p>
      {/* noValidate: the app validates (with the shared rules), not the browser. */}
      <form className="login" noValidate onSubmit={onSubmit}>
        <label htmlFor={emailId}>Email</label>
        <input
          id={emailId}
          type="email"
          autoComplete="username"
          value={email}
          onChange={(e) => setEmail(e.target.value)}
          aria-invalid={errors.email !== null}
          aria-describedby={errors.email ? `${emailId}-error` : undefined}
        />
        {errors.email && (
          <p id={`${emailId}-error`} className="field-error" data-testid="email-error">
            {errors.email}
          </p>
        )}
        <label htmlFor={passwordId}>Password</label>
        <input
          id={passwordId}
          type="password"
          autoComplete="current-password"
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          aria-invalid={errors.password !== null}
          aria-describedby={errors.password ? `${passwordId}-error` : undefined}
        />
        {errors.password && (
          <p id={`${passwordId}-error`} className="field-error" data-testid="password-error">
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
