/**
 * Unit tests for auth.service.
 *
 * @author Animesh Kumar Dubey
 */
import { UnauthorizedException } from '@nestjs/common';
import { JwtService } from '@nestjs/jwt';
import { AuthService } from '../../src/auth/auth.service';
import { DEMO } from '../support/app';

describe('AuthService (unit)', () => {
  const jwt = new JwtService({ secret: 'unit-secret', signOptions: { expiresIn: '1h' } });
  const service = new AuthService(jwt);

  it('signs a one-hour token for the demo user', async () => {
    const result = await service.login(DEMO.email, DEMO.password);
    expect(result.user).toEqual({ email: DEMO.email, name: DEMO.name });
    const payload = await jwt.verifyAsync(result.accessToken);
    expect(payload).toMatchObject({ sub: DEMO.email, name: DEMO.name });
    expect(payload.exp - payload.iat).toBe(3600);
  });

  it('matches the email trimmed and ignoring case, like the shared authenticate', async () => {
    await expect(service.login('  DEMO@Example.com ', DEMO.password)).resolves.toHaveProperty('accessToken');
  });

  it('rejects a wrong password with one generic message', async () => {
    await expect(service.login(DEMO.email, 'wrong-password')).rejects.toThrow(
      new UnauthorizedException('Invalid email or password'),
    );
    await expect(service.login('nobody@example.com', DEMO.password)).rejects.toThrow('Invalid email or password');
  });
});
