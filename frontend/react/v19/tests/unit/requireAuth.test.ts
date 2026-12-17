/**
 * Unit tests for requireAuth.
 *
 * @author Animesh Kumar Dubey
 */
import { makeRequireAuth } from '../../src/auth/requireAuth';
import { createSessionStore } from '../../src/auth/sessionStore';

describe('requireAuth loader', () => {
  it('throws a redirect to /login when signed out', () => {
    const guard = makeRequireAuth(createSessionStore(sessionStorage));
    let thrown: unknown;
    try {
      guard();
    } catch (e) {
      thrown = e;
    }
    expect(thrown).toBeInstanceOf(Response);
    expect((thrown as Response).status).toBe(302);
    expect((thrown as Response).headers.get('Location')).toBe('/login');
  });

  it('lets a signed-in user through', () => {
    const store = createSessionStore(sessionStorage);
    store.signIn({ email: 'demo@example.com', name: 'Demo User' });
    expect(makeRequireAuth(store)()).toBeNull();
  });
});
