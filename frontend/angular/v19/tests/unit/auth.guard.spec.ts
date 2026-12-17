/**
 * Unit tests for auth.guard.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';
import { ActivatedRouteSnapshot, Router, RouterStateSnapshot, UrlTree, provideRouter } from '@angular/router';

import { authGuard } from '../../src/app/auth/auth.guard';
import { AuthService } from '../../src/app/auth/auth.service';

describe('authGuard', () => {
  beforeEach(() => TestBed.configureTestingModule({ providers: [provideRouter([])] }));

  // A functional guard needs an injection context to call inject().
  const run = () =>
    TestBed.runInInjectionContext(() => authGuard({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot));

  it('redirects a signed-out user to /login', () => {
    const result = run() as UrlTree;
    expect(TestBed.inject(Router).serializeUrl(result)).toBe('/login');
  });

  it('lets a signed-in user through', () => {
    TestBed.inject(AuthService).signIn('demo@example.com', 'Passw0rd!');
    expect(run()).toBe(true);
  });
});
