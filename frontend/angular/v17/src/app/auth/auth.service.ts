/**
 * Authentication service that checks demo credentials, holds the signed-in user
 * in a signal and persists it in sessionStorage.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable, computed, signal } from '@angular/core';

import { DEMO_ACCOUNTS, User, authenticate } from '../core/logic/auth';

/** sessionStorage key for the signed-in user (a reload stays signed in, a new tab does not). */
export const SESSION_KEY = 'tutorial.user';

/** Reads the stored user, ignoring anything that is not valid JSON of the right shape. */
function readStoredUser(): User | null {
  try {
    const raw = sessionStorage.getItem(SESSION_KEY);
    const user = raw ? (JSON.parse(raw) as Partial<User>) : null;
    return user && typeof user.email === 'string' && typeof user.name === 'string' ? { email: user.email, name: user.name } : null;
  } catch {
    return null;
  }
}

/**
 * Who is signed in, as a signal.
 *
 * DEMO ONLY: this service stands in for a backend. It checks the password
 * itself with authenticate(DEMO_ACCOUNTS, ...) from the shared logic, which
 * means the demo password ships in the JavaScript bundle. A real app posts
 * the credentials to a server and keeps only a token or session cookie.
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly current = signal<User | null>(readStoredUser());

  /** The signed-in user, or null. Read-only: only signIn/signOut change it. */
  readonly user = this.current.asReadonly();
  /** True while someone is signed in. */
  readonly isSignedIn = computed(() => this.current() !== null);

  /** Checks the credentials; on success stores the user and returns true. */
  signIn(email: string, password: string): boolean {
    const user = authenticate(DEMO_ACCOUNTS, email, password);
    if (!user) return false;
    // Written here rather than in an effect(): storage must be up to date
    // before the router navigates and the guard runs.
    sessionStorage.setItem(SESSION_KEY, JSON.stringify(user));
    this.current.set(user);
    return true;
  }

  /** Forgets the user. */
  signOut(): void {
    sessionStorage.removeItem(SESSION_KEY);
    this.current.set(null);
  }
}
