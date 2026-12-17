/**
 * Unit tests for auth.service.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';

import { AuthService, readStoredUser, SESSION_KEY } from '../../src/app/auth/auth.service';
import { User } from '../../src/app/core/logic/auth';

const DEMO: User = { email: 'demo@example.com', name: 'Demo User' };

describe('AuthService', () => {
  it('signs in with the demo account and stores the user in sessionStorage', () => {
    const auth = TestBed.inject(AuthService);
    let result: User | null = null;
    auth.login(' Demo@Example.com ', 'Passw0rd!').subscribe((u) => (result = u));
    expect(result).toEqual(DEMO);
    expect(auth.isSignedIn()).toBe(true);
    expect(JSON.parse(sessionStorage.getItem(SESSION_KEY)!)).toEqual(DEMO);
  });

  it('answers null for wrong credentials and stays signed out', () => {
    const auth = TestBed.inject(AuthService);
    let result: User | null | undefined;
    auth.login('demo@example.com', 'passw0rd!').subscribe((u) => (result = u));
    expect(result).toBeNull();
    expect(auth.currentUser).toBeNull();
  });

  it('does nothing until the login observable is subscribed', () => {
    const auth = TestBed.inject(AuthService);
    auth.login('demo@example.com', 'Passw0rd!');
    expect(auth.isSignedIn()).toBe(false);
  });

  it('restores the user from sessionStorage (a reload)', () => {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify(DEMO));
    expect(TestBed.inject(AuthService).currentUser).toEqual(DEMO);
  });

  it('ignores a malformed stored value', () => {
    sessionStorage.setItem(SESSION_KEY, '{not json');
    expect(readStoredUser()).toBeNull();
    sessionStorage.setItem(SESSION_KEY, JSON.stringify({ email: 42 }));
    expect(readStoredUser()).toBeNull();
  });

  it('signs out and tells subscribers', () => {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify(DEMO));
    const auth = TestBed.inject(AuthService);
    const seen: (User | null)[] = [];
    auth.user$.subscribe((u) => seen.push(u));
    auth.logout();
    expect(seen).toEqual([DEMO, null]);
    expect(sessionStorage.getItem(SESSION_KEY)).toBeNull();
  });
});
