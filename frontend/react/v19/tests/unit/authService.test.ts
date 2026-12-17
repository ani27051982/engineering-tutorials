/**
 * Unit tests for authService.
 *
 * @author Animesh Kumar Dubey
 */
import { createAuthService } from '../../src/auth/authService';

describe('authService (stand-in for a backend)', () => {
  const service = createAuthService(undefined, 0);

  it('accepts the demo account, ignoring case and spaces in the email', async () => {
    await expect(service.signIn('  DEMO@example.com ', 'Passw0rd!')).resolves.toEqual({
      email: 'demo@example.com',
      name: 'Demo User',
    });
  });

  it('rejects a wrong password with null, not an exception', async () => {
    await expect(service.signIn('demo@example.com', 'WrongPass1')).resolves.toBeNull();
  });

  it('answers asynchronously, like a real request', async () => {
    vi.useFakeTimers();
    try {
      let settled = false;
      const pending = createAuthService(undefined, 500)
        .signIn('demo@example.com', 'Passw0rd!')
        .then(() => (settled = true));
      await vi.advanceTimersByTimeAsync(499);
      expect(settled).toBe(false);
      await vi.advanceTimersByTimeAsync(1);
      await pending;
      expect(settled).toBe(true);
    } finally {
      vi.useRealTimers();
    }
  });
});
