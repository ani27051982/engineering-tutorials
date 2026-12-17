/**
 * Unit tests for session.
 *
 * @author Animesh Kumar Dubey
 */
import React, { Component } from 'react';
import { screen } from '@testing-library/dom';
import { createSessionStore, readStoredUser, SESSION_KEY, SessionProvider, withSession, type SessionProps } from '../../src/auth/session';
import { render } from '../helpers/render';

const demo = { email: 'demo@example.com', name: 'Demo User' };

class Probe extends Component<SessionProps, {}> {
  render() {
    return <p>{this.props.user ? this.props.user.name : 'nobody'}</p>;
  }
}
const ConnectedProbe = withSession<{}>(Probe);

function renderProbe() {
  const store = createSessionStore(sessionStorage);
  render(
    <SessionProvider store={store}>
      <ConnectedProbe />
    </SessionProvider>,
  );
  return store;
}

describe('session store', () => {
  it('starts signed out, signs in, persists under tutorial.user and notifies', () => {
    const store = createSessionStore(sessionStorage);
    const listener = vi.fn();
    const unsubscribe = store.subscribe(listener);
    expect(store.getUser()).toBeNull();
    store.signIn(demo);
    expect(store.getUser()).toEqual(demo);
    expect(JSON.parse(sessionStorage.getItem(SESSION_KEY)!)).toEqual(demo);
    expect(listener).toHaveBeenCalledTimes(1);
    unsubscribe();
    store.signOut();
    expect(listener).toHaveBeenCalledTimes(1);
    expect(sessionStorage.getItem(SESSION_KEY)).toBeNull();
  });

  it('treats corrupt storage as signed out', () => {
    sessionStorage.setItem(SESSION_KEY, '{not json');
    expect(readStoredUser(sessionStorage)).toBeNull();
  });
});

describe('SessionProvider + withSession (legacy context)', () => {
  it('passes the user down and re-renders when the store changes', () => {
    const store = renderProbe();
    expect(screen.getByText('nobody')).toBeInTheDocument();
    store.signIn(demo);
    expect(screen.getByText('Demo User')).toBeInTheDocument();
    store.signOut();
    expect(screen.getByText('nobody')).toBeInTheDocument();
  });

  it('restores the user stored by a previous page load', () => {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify(demo));
    renderProbe();
    expect(screen.getByText('Demo User')).toBeInTheDocument();
  });

  it('names the wrapper for React DevTools', () => {
    expect(ConnectedProbe.displayName).toBe('withSession(Probe)');
  });

  it('unsubscribes when the consumer unmounts', () => {
    const store = createSessionStore(sessionStorage);
    const subscribe = vi.spyOn(store, 'subscribe');
    const { unmount } = render(
      <SessionProvider store={store}>
        <ConnectedProbe />
      </SessionProvider>,
    );
    const unsubscribe = subscribe.mock.results[0].value as () => void;
    expect(typeof unsubscribe).toBe('function');
    unmount();
    // A change after unmount reaches no one (and causes no React warning).
    const errors = vi.spyOn(console, 'error').mockImplementation(() => {});
    store.signIn(demo);
    expect(errors).not.toHaveBeenCalled();
    errors.mockRestore();
  });
});
