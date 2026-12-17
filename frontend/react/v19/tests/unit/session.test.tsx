/**
 * Unit tests for session.
 *
 * @author Animesh Kumar Dubey
 */
import { act, render, screen } from '@testing-library/react';
import { SessionStoreContext, useSession } from '../../src/auth/session';
import { createSessionStore } from '../../src/auth/sessionStore';

function Who() {
  const user = useSession();
  return <p>{user ? user.name : 'nobody'}</p>;
}

describe('useSession', () => {
  it('reads the store provided by <SessionStoreContext value>', () => {
    const store = createSessionStore(sessionStorage);
    render(
      <SessionStoreContext value={store}>
        <Who />
      </SessionStoreContext>,
    );
    expect(screen.getByText('nobody')).toBeInTheDocument();
    act(() => store.signIn({ email: 'demo@example.com', name: 'Demo User' }));
    expect(screen.getByText('Demo User')).toBeInTheDocument();
    act(() => store.signOut());
    expect(screen.getByText('nobody')).toBeInTheDocument();
  });

  it("falls back to the app's store without a provider", () => {
    sessionStorage.setItem('tutorial.user', JSON.stringify({ email: 'demo@example.com', name: 'Demo User' }));
    render(<Who />);
    expect(screen.getByText('Demo User')).toBeInTheDocument();
  });
});
