/**
 * A fake authentication service that stands in for a backend.
 *
 * In a real app the browser would POST the credentials to a server and the
 * password list would never ship to the client. This demo has no server, so
 * the check runs here, behind an async API with a small delay: the
 * components are written exactly as they would be against a real endpoint
 * (await, pending state, error state).
 *
 * @author Animesh Kumar Dubey
 */
import { authenticate, DEMO_ACCOUNTS, type Account, type User } from '../logic/auth';

/** What the login form talks to. Tests can pass their own implementation. */
export interface AuthService {
  /** Resolves with the user, or null when the email/password pair is wrong. */
  signIn(email: string, password: string): Promise<User | null>;
}

/** Builds an auth service over a list of accounts, answering after `delayMs`. */
export function createAuthService(accounts: Account[] = DEMO_ACCOUNTS, delayMs = 150): AuthService {
  return {
    signIn(email, password) {
      return new Promise((resolve) => {
        setTimeout(() => resolve(authenticate(accounts, email, password)), delayMs);
      });
    },
  };
}

/** The instance the app uses. */
export const authService: AuthService = createAuthService();
