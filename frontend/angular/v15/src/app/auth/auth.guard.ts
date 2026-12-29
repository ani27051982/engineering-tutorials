/**
 * Functional CanActivateFn guard that uses inject() to redirect signed-out
 * users to the login page.
 *
 * @author Animesh Kumar Dubey
 */
import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';

import { AuthService } from './auth.service';

/**
 * Keeps signed-out users away from the dashboard.
 *
 * A functional guard (Angular 14.2+): a plain function typed CanActivateFn,
 * listed in `canActivate` like a class guard was. It runs in an injection
 * context, so it gets its dependencies with inject(); there is no class to
 * write, provide or mock.
 *
 * Returning a UrlTree (instead of navigating and returning false) lets the
 * router cancel this navigation and redirect in one step.
 */
export const authGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  return auth.isSignedIn() || inject(Router).parseUrl('/login');
};
