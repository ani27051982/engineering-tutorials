/**
 * Unit tests for session.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import { act, render, screen } from '@testing-library/react';
import { readStoredUser, SESSION_KEY, SessionProvider, useSession, type Session } from '../../src/auth/session';

const demo = { email: 'demo@example.com', name: 'Demo User' };

function capture() {
  const seen: { current: Session | null } = { current: null };
  function Probe() {
    seen.current = useSession();
    return <p>{seen.current.user ? seen.current.user.name : 'nobody'}</p>;
  }
  render(
    <SessionProvider storage={sessionStorage}>
      <Probe />
    </SessionProvider>,
  );
  return seen;
}

describe('session context', () => {
  it('starts signed out, signs in and persists under tutorial.user', () => {
    const session = capture();
    expect(screen.getByText('nobody')).toBeInTheDocument();
    act(() => session.current!.signIn(demo));
    expect(screen.getByText('Demo User')).toBeInTheDocument();
    expect(JSON.parse(sessionStorage.getItem(SESSION_KEY)!)).toEqual(demo);
  });

  it('restores the user stored by a previous page load, and signs out', () => {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify(demo));
    const session = capture();
    expect(screen.getByText('Demo User')).toBeInTheDocument();
    act(() => session.current!.signOut());
    expect(screen.getByText('nobody')).toBeInTheDocument();
    expect(sessionStorage.getItem(SESSION_KEY)).toBeNull();
  });

  it('treats corrupt storage as signed out', () => {
    sessionStorage.setItem(SESSION_KEY, '{not json');
    expect(readStoredUser(sessionStorage)).toBeNull();
  });

  it('throws a clear error outside the provider', () => {
    const spy = vi.spyOn(console, 'error').mockImplementation(() => {});
    function Orphan() {
      useSession();
      return null;
    }
    expect(() => render(<Orphan />)).toThrow('useSession must be used inside <SessionProvider>');
    spy.mockRestore();
  });
});
