/**
 * Class-based CanActivate guard using inject() that redirects signed-out users
 * to the login page before the dashboard loads.
 *
 * @author Animesh Kumar Dubey
 */
import { inject, Injectable } from '@angular/core';
import { CanActivate, Router, UrlTree } from '@angular/router';

import { AuthService } from './auth.service';

/**
 * Keeps signed-out users away from the dashboard.
 *
 * Still a class implementing CanActivate, registered by class in the route's
 * `canActivate` array, but its dependencies come from inject() in field
 * initializers (Angular 14) instead of a constructor. Since 14.2 the
 * whole guard can also be a plain function built on the same inject(); the
 * Angular 15 folder writes it that way.
 *
 * Returning a UrlTree (rather than calling router.navigate() and returning
 * false) lets the router cancel the navigation and redirect in one step.
 */
@Injectable({ providedIn: 'root' })
export class AuthGuard implements CanActivate {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  canActivate(): boolean | UrlTree {
    return this.auth.isSignedIn() || this.router.parseUrl('/login');
  }
}
