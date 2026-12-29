/**
 * React 15 class sign-in page with controlled inputs, validation, callback refs
 * for focus, an injectable auth service and session sign-in.
 *
 * @author Animesh Kumar Dubey
 */
import PropTypes from 'prop-types';
import React, { Component } from 'react';
import type { RouteComponentProps } from 'react-router-dom';
import { hasErrors, validateLogin, type LoginErrors } from '../logic/auth';
import { authService as defaultAuthService, type AuthService } from './authService';
import { sessionStoreShape, withSession, type SessionProps } from './session';

const NO_ERRORS: LoginErrors = { email: null, password: null };

/** Props: the router's (history), the session's, and an injectable service. */
export interface LoginPageProps extends RouteComponentProps<{}>, SessionProps {
  /** Optional: `defaultProps` supplies the real one. */
  authService?: AuthService;
}

interface LoginState {
  email: string;
  password: string;
  errors: LoginErrors;
  serverError: string | null;
  pending: boolean;
}

/**
 * The sign-in form, as a React 15 class.
 *
 * - Controlled inputs: the values live in `this.state`, `onChange` writes
 *   them back.
 * - Handlers are class-property arrow functions, so `this` is bound (ES6
 *   classes do not autobind; `createReactClass` did).
 * - Callback refs keep the input elements, to focus the first invalid one.
 * - `this.mounted` guards the `setState` after the async sign-in: if the
 *   page has gone by then, React 15 would warn about setState on an
 *   unmounted component.
 */
export class LoginPageView extends Component<LoginPageProps, LoginState> {
  static propTypes = {
    authService: PropTypes.shape({ signIn: PropTypes.func.isRequired }).isRequired,
    session: sessionStoreShape.isRequired,
    history: PropTypes.shape({ push: PropTypes.func.isRequired }).isRequired,
  };

  // Used when the parent passes no authService (the app); tests pass a fake.
  static defaultProps = { authService: defaultAuthService };

  state: LoginState = { email: '', password: '', errors: NO_ERRORS, serverError: null, pending: false };

  private mounted = false;
  private emailInput: HTMLInputElement | null = null;
  private passwordInput: HTMLInputElement | null = null;

  componentDidMount() {
    this.mounted = true;
  }

  componentWillUnmount() {
    this.mounted = false;
  }

  onEmailChange = (event: React.FormEvent<HTMLInputElement>) => {
    // Read the value now: React 15 pools events, so `event` is reused
    // (and emptied) after this handler returns.
    const email = event.currentTarget.value;
    this.setState(() => ({ email }));
  };

  onPasswordChange = (event: React.FormEvent<HTMLInputElement>) => {
    const password = event.currentTarget.value;
    this.setState(() => ({ password }));
  };

  onSubmit = (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const { email, password } = this.state;
    const errors = validateLogin({ email, password });
    // Inside a React event handler, so these updates are batched.
    this.setState(() => ({ errors, serverError: null }));
    if (hasErrors(errors)) {
      if (errors.email && this.emailInput) this.emailInput.focus();
      else if (this.passwordInput) this.passwordInput.focus();
      return;
    }
    this.setState(() => ({ pending: true }));
    // `!`: TypeScript's React 15 types do not know about defaultProps.
    this.props.authService!.signIn(email, password).then(
      (user) => {
        if (!this.mounted) return;
        if (!user) {
          this.setState(() => ({ pending: false, serverError: 'Invalid email or password' }));
          return;
        }
        this.props.session.signIn(user);
        this.props.history.push('/dashboard');
      },
      () => {
        // No answer at all (offline, server down): that is not a wrong password.
        if (this.mounted) this.setState(() => ({ pending: false, serverError: 'Could not sign in. Try again.' }));
      },
    );
  };

  render() {
    const { email, password, errors, serverError, pending } = this.state;
    return (
      <div>
        <h1>Sign in</h1>
        <p className="muted">
          Demo account: <code>demo@example.com</code> / <code>Passw0rd!</code>
        </p>
        {/* noValidate: the app validates (with the shared rules), not the browser. */}
        <form className="login" noValidate onSubmit={this.onSubmit}>
          <label htmlFor="login-email">Email</label>
          <input
            id="login-email"
            ref={(el) => (this.emailInput = el)}
            type="email"
            autoComplete="username"
            value={email}
            onChange={this.onEmailChange}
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
            ref={(el) => (this.passwordInput = el)}
            type="password"
            autoComplete="current-password"
            value={password}
            onChange={this.onPasswordChange}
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
      </div>
    );
  }
}

/** The page as the router mounts it: the view connected to the session. */
export const LoginPage = withSession(LoginPageView);
