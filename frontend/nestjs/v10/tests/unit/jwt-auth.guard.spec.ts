/**
 * Unit tests for jwt-auth.guard.
 *
 * @author Animesh Kumar Dubey
 */
import { Controller, ExecutionContext, Get, UnauthorizedException } from '@nestjs/common';
import { Reflector } from '@nestjs/core';
import { JwtService } from '@nestjs/jwt';
import { JwtAuthGuard, bearerToken } from '../../src/auth/jwt-auth.guard';
import { Public } from '../../src/auth/public.decorator';

@Controller()
class SampleController {
  @Get() privateRoute() {}
  @Public() @Get('open') openRoute() {}
}

@Public()
@Controller()
class OpenController {
  @Get() anything() {}
}

/** A hand-made HTTP ExecutionContext: enough for the guard. */
function httpContext(handler: () => void, cls: object, headers: Record<string, string> = {}) {
  const request: any = { headers };
  const context = {
    getHandler: () => handler,
    getClass: () => cls,
    getType: () => 'http',
    switchToHttp: () => ({ getRequest: () => request }),
  } as unknown as ExecutionContext;
  return { context, request };
}

describe('JwtAuthGuard (unit)', () => {
  const jwt = new JwtService({ secret: 'unit-secret' });
  const guard = new JwtAuthGuard(new Reflector(), jwt);

  it('lets @Public() routes and controllers through without a token', async () => {
    await expect(guard.canActivate(httpContext(SampleController.prototype.openRoute, SampleController).context)).resolves.toBe(true);
    await expect(guard.canActivate(httpContext(OpenController.prototype.anything, OpenController).context)).resolves.toBe(true);
  });

  it('rejects a protected route without a token (fails closed)', async () => {
    const { context } = httpContext(SampleController.prototype.privateRoute, SampleController);
    await expect(guard.canActivate(context)).rejects.toBeInstanceOf(UnauthorizedException);
  });

  it('rejects a token signed with another secret', async () => {
    const forged = await new JwtService({ secret: 'other' }).signAsync({ sub: 'x@example.com', name: 'X' });
    const { context } = httpContext(SampleController.prototype.privateRoute, SampleController, { authorization: `Bearer ${forged}` });
    await expect(guard.canActivate(context)).rejects.toBeInstanceOf(UnauthorizedException);
  });

  it('accepts a valid token and puts the user on the request', async () => {
    const token = await jwt.signAsync({ sub: 'demo@example.com', name: 'Demo User' });
    const { context, request } = httpContext(SampleController.prototype.privateRoute, SampleController, { authorization: `Bearer ${token}` });
    await expect(guard.canActivate(context)).resolves.toBe(true);
    expect(request.user).toEqual({ email: 'demo@example.com', name: 'Demo User' });
  });

  it('parses only well-formed Bearer headers', () => {
    expect(bearerToken('Bearer abc')).toBe('abc');
    expect(bearerToken('Basic abc')).toBeUndefined();
    expect(bearerToken('Bearer')).toBeUndefined();
    expect(bearerToken(undefined)).toBeUndefined();
  });
});
