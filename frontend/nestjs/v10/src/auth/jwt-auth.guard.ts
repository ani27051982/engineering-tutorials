/**
 * Global NestJS guard that verifies the bearer JWT on REST and GraphQL requests
 * unless the route is marked public.
 *
 * @author Animesh Kumar Dubey
 */
import { CanActivate, ExecutionContext, Injectable, UnauthorizedException } from '@nestjs/common';
import { Reflector } from '@nestjs/core';
import { GqlContextType, GqlExecutionContext } from '@nestjs/graphql';
import { JwtService } from '@nestjs/jwt';
import { AuthenticatedRequest, JwtPayload } from './jwt-payload';
import { IS_PUBLIC_KEY } from './public.decorator';

/**
 * Checks `Authorization: Bearer <jwt>` on every request.
 *
 * Registered globally with `APP_GUARD` in AuthModule, so it also runs for
 * GraphQL resolvers. Routes opt out with `@Public()`.
 */
@Injectable()
export class JwtAuthGuard implements CanActivate {
  constructor(
    private readonly reflector: Reflector,
    private readonly jwt: JwtService,
  ) {}

  /** Lets public routes through; otherwise verifies the token and sets `request.user`. */
  async canActivate(context: ExecutionContext): Promise<boolean> {
    // Method metadata wins over class metadata, so one route of a public
    // controller could still be made private with @SetMetadata(IS_PUBLIC_KEY, false).
    const isPublic = this.reflector.getAllAndOverride<boolean>(IS_PUBLIC_KEY, [
      context.getHandler(),
      context.getClass(),
    ]);
    if (isPublic) return true;

    const request = this.requestOf(context);
    const token = bearerToken(request?.headers?.authorization);
    if (!token) throw new UnauthorizedException();
    try {
      const payload = await this.jwt.verifyAsync<JwtPayload>(token);
      request.user = { email: payload.sub, name: payload.name };
    } catch {
      // Expired, tampered with or signed with another secret: all the same to the client.
      throw new UnauthorizedException();
    }
    return true;
  }

  /** HTTP and GraphQL keep the request in different places. */
  private requestOf(context: ExecutionContext): AuthenticatedRequest {
    if (context.getType<GqlContextType>() === 'graphql') {
      return GqlExecutionContext.create(context).getContext<{ req: AuthenticatedRequest }>().req;
    }
    return context.switchToHttp().getRequest<AuthenticatedRequest>();
  }
}

/** The token from an `Authorization: Bearer <token>` header, or undefined. */
export function bearerToken(header: string | undefined): string | undefined {
  const [scheme, token] = (header ?? '').split(' ');
  return scheme === 'Bearer' && token ? token : undefined;
}
