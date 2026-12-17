/**
 * Regression tests for route-security.regression.
 *
 * @author Animesh Kumar Dubey
 */
import { RequestMethod, Type } from '@nestjs/common';
import { METHOD_METADATA, PATH_METADATA } from '@nestjs/common/constants';
import { Reflector } from '@nestjs/core';
import { AuthController } from '../../src/auth/auth.controller';
import { IS_PUBLIC_KEY } from '../../src/auth/public.decorator';
import { CatalogController } from '../../src/catalog/catalog.controller';
import { DashboardController } from '../../src/dashboard/dashboard.controller';
import { HealthController } from '../../src/health/health.controller';
import { TodosController } from '../../src/todos/todos.controller';
import { WhatsNewController } from '../../src/whats-new/whats-new.controller';

/** Every REST controller in the app. Add new ones here. */
const CONTROLLERS: Type[] = [AuthController, CatalogController, DashboardController, HealthController, TodosController, WhatsNewController];

/** "public GET /products/:id" style lines, read from the route metadata Nest itself uses. */
function routes(): string[] {
  const reflector = new Reflector();
  const lines: string[] = [];
  for (const cls of CONTROLLERS) {
    const base: string = Reflect.getMetadata(PATH_METADATA, cls) ?? '';
    for (const name of Object.getOwnPropertyNames(cls.prototype)) {
      const handler = cls.prototype[name];
      const method = Reflect.getMetadata(METHOD_METADATA, handler);
      if (name === 'constructor' || method === undefined) continue;
      const path = [base, Reflect.getMetadata(PATH_METADATA, handler)].filter((p) => p && p !== '/').join('/');
      const isPublic = reflector.getAllAndOverride<boolean>(IS_PUBLIC_KEY, [handler, cls]) === true;
      lines.push(`${isPublic ? 'public' : 'private'} ${RequestMethod[method]} /${path}`);
    }
  }
  return lines.sort();
}

/**
 * Bug guarded: a route that needs a sign-in marked @Public() (easy to do with
 * a class-level decorator), or a public route that forgot @Public(). The
 * public/private split is part of api.md, so any change must be deliberate.
 */
describe('regression: exactly the documented routes are public', () => {
  it('matches api.md', () => {
    expect(routes()).toEqual(
      [
        'private DELETE /todos',
        'private DELETE /todos/:id',
        'private GET /auth/me',
        'private GET /dashboard',
        'private GET /orders',
        'private GET /todos',
        'private PATCH /todos/:id',
        'private POST /todos',
        'public GET /categories',
        'public GET /health',
        'public GET /products',
        'public GET /products/:id',
        'public GET /whats-new',
        'public GET /whats-new/docs/*path',
        'public GET /whats-new/json-log',
        'public GET /whats-new/cached-clock',
        'public GET /whats-new/runtime',
        'public POST /auth/login',
      ].sort(),
    );
  });
});
