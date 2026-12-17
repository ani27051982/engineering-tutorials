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
 * A functional guard: a plain function, no class and no CanActivate
 * interface. Returning a UrlTree (instead of calling navigate()) lets the
 * router cancel this navigation and start the redirect as one step.
 */
export const authGuard: CanActivateFn = () => {
  return inject(AuthService).isSignedIn() ? true : inject(Router).createUrlTree(['/login']);
};
