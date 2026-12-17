/**
 * CurrentUser parameter decorator that injects the user the JWT guard attached
 * to the request into a controller method.
 *
 * @author Animesh Kumar Dubey
 */
import { ExecutionContext, createParamDecorator } from '@nestjs/common';
import { User } from '../logic/auth';
import { AuthenticatedRequest } from './jwt-payload';

/**
 * `@CurrentUser() user: User` in a controller method: the user the guard
 * found in the token. Only meaningful on routes that are not `@Public()`.
 */
export const CurrentUser = createParamDecorator((_data: unknown, context: ExecutionContext): User => {
  return context.switchToHttp().getRequest<AuthenticatedRequest>().user as User;
});
