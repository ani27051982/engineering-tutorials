/**
 * Unit tests for auth.service.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';

import { AuthService, SESSION_KEY } from '../../src/app/auth/auth.service';

describe('AuthService', () => {
  it('signs in the demo account (email trimmed, any case) and stores it in sessionStorage', () => {
    const auth = TestBed.inject(AuthService);
    expect(auth.isSignedIn()).toBe(false);
    expect(auth.signIn('  DEMO@example.com ', 'Passw0rd!')).toBe(true);
    expect(auth.user()).toEqual({ email: 'demo@example.com', name: 'Demo User' });
    expect(auth.isSignedIn()).toBe(true);
    expect(JSON.parse(sessionStorage.getItem(SESSION_KEY)!)).toEqual({ email: 'demo@example.com', name: 'Demo User' });
  });

  it('rejects a wrong password and stores nothing', () => {
    const auth = TestBed.inject(AuthService);
    expect(auth.signIn('demo@example.com', 'WrongPass1')).toBe(false);
    expect(auth.user()).toBeNull();
    expect(sessionStorage.getItem(SESSION_KEY)).toBeNull();
  });

  it('signs out and clears the session', () => {
    const auth = TestBed.inject(AuthService);
    auth.signIn('demo@example.com', 'Passw0rd!');
    auth.signOut();
    expect(auth.isSignedIn()).toBe(false);
    expect(sessionStorage.getItem(SESSION_KEY)).toBeNull();
  });

  it('restores the user from sessionStorage, as after a reload', () => {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify({ email: 'demo@example.com', name: 'Demo User' }));
    expect(TestBed.inject(AuthService).user()?.name).toBe('Demo User');
  });

  it('ignores a corrupt stored value', () => {
    sessionStorage.setItem(SESSION_KEY, '{not json');
    expect(TestBed.inject(AuthService).user()).toBeNull();
  });
});
