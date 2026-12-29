/**
 * Integration tests for auth-guard.
 *
 * @author Animesh Kumar Dubey
 */
import { ExecutionContext, INestApplication, UnauthorizedException } from '@nestjs/common';
import { Reflector } from '@nestjs/core';
import { JwtService } from '@nestjs/jwt';
import { AuthController } from '../../src/auth/auth.controller';
import { JwtAuthGuard } from '../../src/auth/jwt-auth.guard';
import { TodosController } from '../../src/todos/todos.controller';
import { createApp, DEMO } from '../support/app';

/** Login, the real JwtService from JwtModule.registerAsync, and the guard. */
describe('auth: login issues a token the global guard accepts', () => {
  let app: INestApplication;
  let guard: JwtAuthGuard;
  const contextFor = (handler: (...args: any[]) => unknown, cls: object, headers: Record<string, string>) => {
    const request: any = { headers };
    return {
      request,
      context: {
        getHandler: () => handler,
        getClass: () => cls,
        getType: () => 'http',
        switchToHttp: () => ({ getRequest: () => request }),
      } as unknown as ExecutionContext,
    };
  };

  beforeAll(async () => {
    process.env.JWT_SECRET = 'integration-secret';
    app = await createApp();
    guard = new JwtAuthGuard(app.get(Reflector), app.get(JwtService));
  });
  afterAll(async () => {
    delete process.env.JWT_SECRET;
    await app.close();
  });

  it('signs with JWT_SECRET read through ConfigService', async () => {
    const { accessToken } = await app.get(AuthController).login({ email: DEMO.email, password: DEMO.password });
    await expect(new JwtService({ secret: 'integration-secret' }).verifyAsync(accessToken)).resolves.toMatchObject({
      sub: DEMO.email,
    });
    await expect(new JwtService({ secret: 'dev-only-secret' }).verifyAsync(accessToken)).rejects.toThrow();
  });

  it('lets the token through to a protected controller and sets the user', async () => {
    const { accessToken } = await app.get(AuthController).login({ email: DEMO.email, password: DEMO.password });
    const { context, request } = contextFor(TodosController.prototype.list, TodosController, {
      authorization: `Bearer ${accessToken}`,
    });
    await expect(guard.canActivate(context)).resolves.toBe(true);
    expect(app.get(AuthController).me(request.user)).toEqual({ email: DEMO.email, name: DEMO.name });
  });

  it('blocks the same controller without a token', async () => {
    const { context } = contextFor(TodosController.prototype.list, TodosController, {});
    await expect(guard.canActivate(context)).rejects.toBeInstanceOf(UnauthorizedException);
  });
});

describe('the signing secret', () => {
  const saved = { ...process.env };
  afterEach(() => {
    process.env = { ...saved };
  });

  it('refuses to start in production with the default secret, which everyone can read in this repository', async () => {
    delete process.env.JWT_SECRET;
    process.env.NODE_ENV = 'production';
    await expect(createApp()).rejects.toThrow('Set JWT_SECRET');
  });
});
