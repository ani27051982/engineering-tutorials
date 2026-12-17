/**
 * Class-based CanActivate guard that redirects signed-out users to the login
 * page before the dashboard loads.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable } from '@angular/core';
import { CanActivate, Router, UrlTree } from '@angular/router';

import { AuthService } from './auth.service';

/**
 * Keeps signed-out users away from the dashboard.
 *
 * Angular 13 guards are still classes implementing CanActivate, registered by
 * class in the route's `canActivate` array. Returning a UrlTree (rather than
 * calling router.navigate() and returning false) lets the router cancel the
 * navigation and redirect in one step, without a flash of the old page.
 */
@Injectable({ providedIn: 'root' })
export class AuthGuard implements CanActivate {
  constructor(private readonly auth: AuthService, private readonly router: Router) {}

  canActivate(): boolean | UrlTree {
    return this.auth.isSignedIn() || this.router.parseUrl('/login');
  }
}
