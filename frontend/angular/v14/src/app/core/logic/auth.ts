/**
 * Sign-in validation and the credential check.
 *
 * Generated from frontend/shared/logic: edit it there and run `make sync`.
 *
 * @author Animesh Kumar Dubey
 */

export interface User {
  email: string;
  name: string;
}

/** A stored account. Only the demo backends hold these; never the browser in a real app. */
export interface Account extends User {
  password: string;
}

export interface LoginForm {
  email: string;
  password: string;
}

/** null means the field is valid. */
export interface LoginErrors {
  email: string | null;
  password: string | null;
}

export const MIN_PASSWORD_LENGTH = 8;
const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

export function validateLogin(form: LoginForm): LoginErrors {
  const email = form.email.trim();
  let emailError: string | null = null;
  if (!email) emailError = 'Email is required';
  else if (!EMAIL_PATTERN.test(email)) emailError = 'Enter a valid email';

  let passwordError: string | null = null;
  if (!form.password) passwordError = 'Password is required';
  else if (form.password.length < MIN_PASSWORD_LENGTH) passwordError = 'Password must be at least 8 characters';

  return { email: emailError, password: passwordError };
}

export function hasErrors(errors: LoginErrors): boolean {
  return errors.email !== null || errors.password !== null;
}

/** Email matches trimmed and case-insensitive; the password must match exactly. */
export function authenticate(accounts: Account[], email: string, password: string): User | null {
  const wanted = email.trim().toLowerCase();
  const account = accounts.find((a) => a.email.toLowerCase() === wanted && a.password === password);
  return account ? { email: account.email, name: account.name } : null;
}

/**
 * The demo account. The single-page apps keep it in a fake auth service that
 * stands in for a backend; Next.js and NestJS check it on the server.
 */
export const DEMO_ACCOUNTS: Account[] = [
  { email: 'demo@example.com', password: 'Passw0rd!', name: 'Demo User' },
];
