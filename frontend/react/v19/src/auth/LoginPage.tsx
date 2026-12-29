/**
 * Sign-in page built with a form action and useActionState that validates,
 * calls the auth service, signs in and focuses invalid fields.
 *
 * @author Animesh Kumar Dubey
 */
import { useActionState, useEffect, useId, useRef } from 'react';
import { useNavigate } from 'react-router';
import { TextField } from '../app/TextField';
import { hasErrors, validateLogin, type LoginErrors } from '../logic/auth';
import { authService as defaultAuthService, type AuthService } from './authService';
import { useSessionStore } from './session';
import { SubmitButton } from './SubmitButton';

/** What the sign-in action returns; React keeps it as the form's state. */
export interface LoginState {
  /** Echoed back so the inputs keep the email after React resets the form. */
  email: string;
  errors: LoginErrors;
  serverError: string | null;
}

const INITIAL: LoginState = { email: '', errors: { email: null, password: null }, serverError: null };

/** Props exist only so tests can inject a fake service; the app uses the default. */
export interface LoginPageProps {
  authService?: AuthService;
}

/**
 * The sign-in form, written with React 19 **Actions**.
 *
 * - `<form action={formAction}>`: React calls the action with the form's
 *   `FormData` inside a transition. No `onSubmit`, no `preventDefault`, no
 *   `useState` per field: the inputs are uncontrolled.
 * - `useActionState(action, initial)` keeps what the action returned (the
 *   errors) and gives `isPending`.
 * - `useFormStatus()` in `<SubmitButton>` disables the button while pending.
 * - After a successful action React resets the form; `defaultValue`
 *   from the returned state keeps the email.
 */
export function LoginPage({ authService = defaultAuthService }: LoginPageProps) {
  const id = useId();
  const navigate = useNavigate();
  const sessionStore = useSessionStore();
  const emailRef = useRef<HTMLInputElement>(null);
  const passwordRef = useRef<HTMLInputElement>(null);

  const [state, formAction] = useActionState<LoginState, FormData>(async (_previous, formData) => {
    const email = String(formData.get('email') ?? '');
    const password = String(formData.get('password') ?? '');
    // Validate first: no point asking the server about "short".
    const errors = validateLogin({ email, password });
    if (hasErrors(errors)) return { email, errors, serverError: null };
    // An error thrown here would replace the page with the error screen, so a
    // failed request becomes state too (undefined; null means wrong password).
    const user = await authService.signIn(email, password).catch(() => undefined);
    if (!user) {
      const serverError = user === null ? 'Invalid email or password' : 'Could not sign in. Try again.';
      return { email, errors: INITIAL.errors, serverError };
    }
    sessionStore.signIn(user);
    navigate('/dashboard');
    return INITIAL;
  }, INITIAL);

  // Move focus to the first invalid field, through refs passed as props.
  useEffect(() => {
    if (state.errors.email) emailRef.current?.focus();
    else if (state.errors.password) passwordRef.current?.focus();
  }, [state]);

  return (
    <>
      <title>Sign in · React 19 tutorial</title>
      <h1>Sign in</h1>
      <p className="muted">
        Demo account: <code>demo@example.com</code> / <code>Passw0rd!</code>
      </p>
      {/* noValidate: the app validates (with the shared rules), not the browser. */}
      <form className="login" noValidate action={formAction}>
        <TextField
          id={`${id}-email`}
          ref={emailRef}
          label="Email"
          name="email"
          type="email"
          autoComplete="username"
          defaultValue={state.email}
          error={state.errors.email}
          errorTestId="email-error"
        />
        <TextField
          id={`${id}-password`}
          ref={passwordRef}
          label="Password"
          name="password"
          type="password"
          autoComplete="current-password"
          error={state.errors.password}
          errorTestId="password-error"
        />
        {state.serverError && <p role="alert">{state.serverError}</p>}
        <SubmitButton pendingText="Checking…">Sign in</SubmitButton>
      </form>
    </>
  );
}
