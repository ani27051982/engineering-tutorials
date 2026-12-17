/**
 * Unit tests for auth.guard.
 *
 * @author Animesh Kumar Dubey
 */
import { Component, EnvironmentInjector } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRouteSnapshot, provideRouter, Router, RouterStateSnapshot, UrlTree } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import { authGuard } from '../../src/app/auth/auth.guard';
import { AuthService } from '../../src/app/auth/auth.service';

@Component({ standalone: true, template: '<h1>Secret</h1>' })
class SecretComponent {}

@Component({ standalone: true, template: '<h1>Sign in</h1>' })
class LoginStubComponent {}

describe('authGuard', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([
          { path: 'secret', component: SecretComponent, canActivate: [authGuard] },
          { path: 'login', component: LoginStubComponent },
        ]),
      ],
    });
  });

  it('is a plain function: run in an injection context, it returns a UrlTree when signed out', () => {
    const tree = TestBed.inject(EnvironmentInjector).runInContext(() =>
      authGuard({} as ActivatedRouteSnapshot, { url: '/secret' } as RouterStateSnapshot),
    );
    expect(tree instanceof UrlTree).toBe(true);
    expect(TestBed.inject(Router).serializeUrl(tree as UrlTree)).toBe('/login');
  });

  // RouterTestingHarness (Angular 15.2) drives real navigations without an app shell.
  it('redirects a signed-out navigation to /login', async () => {
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl('/secret');
    expect(TestBed.inject(Router).url).toBe('/login');
    expect(harness.routeNativeElement?.textContent).toBe('Sign in');
  });

  it('lets a signed-in user through', async () => {
    TestBed.inject(AuthService).login('demo@example.com', 'Passw0rd!').subscribe();
    const harness = await RouterTestingHarness.create();
    const page = await harness.navigateByUrl('/secret', SecretComponent);
    expect(page).toBeInstanceOf(SecretComponent);
    expect(TestBed.inject(Router).url).toBe('/secret');
  });
});
