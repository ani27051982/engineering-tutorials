/**
 * Unit tests for auth.guard.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';
import { Router, UrlTree } from '@angular/router';
import { RouterTestingModule } from '@angular/router/testing';

import { AuthGuard } from '../../src/app/auth/auth.guard';
import { AuthService } from '../../src/app/auth/auth.service';

describe('AuthGuard', () => {
  beforeEach(() => TestBed.configureTestingModule({ imports: [RouterTestingModule] }));

  it('redirects signed-out users to /login', () => {
    const result = TestBed.inject(AuthGuard).canActivate();
    expect(result instanceof UrlTree).toBe(true);
    expect(TestBed.inject(Router).serializeUrl(result as UrlTree)).toBe('/login');
  });

  it('lets signed-in users through', () => {
    TestBed.inject(AuthService).login('demo@example.com', 'Passw0rd!').subscribe();
    expect(TestBed.inject(AuthGuard).canActivate()).toBe(true);
  });
});
