/**
 * Unit tests for sessionStore.
 *
 * @author Animesh Kumar Dubey
 */
import { createSessionStore, SESSION_KEY } from '../../src/auth/sessionStore';

const demo = { email: 'demo@example.com', name: 'Demo User' };

describe('sessionStore', () => {
  it('starts signed out and persists a sign-in under tutorial.user', () => {
    const store = createSessionStore(sessionStorage);
    expect(store.getSnapshot()).toBeNull();
    store.signIn(demo);
    expect(JSON.parse(sessionStorage.getItem(SESSION_KEY)!)).toEqual(demo);
    expect(store.getSnapshot()).toEqual(demo);
  });

  it('restores the user a previous page load stored', () => {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify(demo));
    expect(createSessionStore(sessionStorage).getSnapshot()).toEqual(demo);
  });

  it('notifies subscribers and stops after unsubscribe', () => {
    const store = createSessionStore(sessionStorage);
    const listener = vi.fn();
    const unsubscribe = store.subscribe(listener);
    store.signIn(demo);
    store.signOut();
    unsubscribe();
    store.signIn(demo);
    expect(listener).toHaveBeenCalledTimes(2);
    expect(store.getSnapshot()).toEqual(demo);
  });

  it('treats corrupt storage as signed out', () => {
    sessionStorage.setItem(SESSION_KEY, '{not json');
    expect(createSessionStore(sessionStorage).getSnapshot()).toBeNull();
  });
});
