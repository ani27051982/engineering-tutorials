/**
 * Authentication service that checks demo credentials, keeps the signed-in user
 * in a BehaviorSubject and persists it in sessionStorage.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable } from '@angular/core';
import { BehaviorSubject, defer, Observable, of } from 'rxjs';

import { authenticate, DEMO_ACCOUNTS, User } from '../core/logic/auth';

/** The sessionStorage key that keeps the signed-in user across reloads. */
export const SESSION_KEY = 'tutorial.user';

/**
 * Who is signed in. The user is kept in sessionStorage, so a reload keeps
 * you signed in but closing the tab signs you out.
 *
 * There is no backend in this tutorial: login() checks the credentials with
 * authenticate(DEMO_ACCOUNTS, ...) from the shared logic, standing in for a
 * POST to a real API. Never ship passwords to the browser in a real app.
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly user = new BehaviorSubject<User | null>(readStoredUser());
  /** The signed-in user, or null; emits on every sign-in and sign-out. */
  readonly user$ = this.user.asObservable();

  /** The user right now, for code that cannot wait for an observable (guards). */
  get currentUser(): User | null {
    return this.user.value;
  }

  isSignedIn(): boolean {
    return this.user.value !== null;
  }

  /**
   * Checks the credentials and, on success, stores the user. Returns an
   * observable like HttpClient would; defer() makes it lazy, so nothing
   * happens until someone subscribes (just like a real request).
   */
  login(email: string, password: string): Observable<User | null> {
    return defer(() => {
      const user = authenticate(DEMO_ACCOUNTS, email, password);
      if (user) {
        sessionStorage.setItem(SESSION_KEY, JSON.stringify(user));
        this.user.next(user);
      }
      return of(user);
    });
  }

  /** Forgets the user. */
  logout(): void {
    sessionStorage.removeItem(SESSION_KEY);
    this.user.next(null);
  }
}

/**
 * Reads the stored user, ignoring anything malformed: sessionStorage is
 * outside the app's control (another tab or a curious user can edit it).
 */
export function readStoredUser(): User | null {
  try {
    const raw = sessionStorage.getItem(SESSION_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Partial<User> | null;
    if (parsed && typeof parsed.email === 'string' && typeof parsed.name === 'string') {
      return { email: parsed.email, name: parsed.name };
    }
  } catch {
    // Corrupt JSON: treat as signed out.
  }
  return null;
}
