/**
 * Named regression: "useSyncExternalStore re-renders forever".
 *
 * getSnapshot must return the same object while nothing has changed. An
 * implementation that did `JSON.parse(sessionStorage.getItem(...))` on every
 * call returned a new object each time; React compares snapshots with
 * Object.is, saw a "change" on every check and looped until it threw
 * "Maximum update depth exceeded".
 *
 * @author Animesh Kumar Dubey
 */
import { createSessionStore, SESSION_KEY } from '../../src/auth/sessionStore';

describe('regression: session snapshot is cached', () => {
  afterEach(() => sessionStorage.clear());

  it('returns the identical object until the stored user changes', () => {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify({ email: 'demo@example.com', name: 'Demo User' }));
    const store = createSessionStore(sessionStorage);
    const first = store.getSnapshot();
    expect(store.getSnapshot()).toBe(first);
    store.signIn({ email: 'other@example.com', name: 'Other' });
    expect(store.getSnapshot()).not.toBe(first);
    expect(store.getSnapshot()).toBe(store.getSnapshot());
  });
});
