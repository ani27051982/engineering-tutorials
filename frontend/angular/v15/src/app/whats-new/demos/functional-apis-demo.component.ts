/**
 * Demo component that runs the functional auth guard on demand and lists
 * requests tagged by the functional interceptor.
 *
 * @author Animesh Kumar Dubey
 */
import { AsyncPipe, NgFor } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, EnvironmentInjector, inject } from '@angular/core';
import { ActivatedRouteSnapshot, Router, RouterStateSnapshot, UrlTree } from '@angular/router';

import { authGuard } from '../../auth/auth.guard';
import { AuthService } from '../../auth/auth.service';
import { HttpActivityService } from '../../core/http/http-activity.service';

/**
 * Functional guards (since 14.2) and interceptors (new in 15). Both are plain
 * functions that call inject(); this demo runs the real authGuard on demand and shows
 * the requests the real apiInterceptor tagged.
 */
@Component({
  selector: 'app-functional-apis-demo',
  standalone: true,
  imports: [NgFor, AsyncPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="demo" data-testid="whatsnew-demo">
      <h2>Functional guards and interceptors</h2>
      <p><code>authGuard</code> and <code>apiInterceptor</code> are plain functions. Run the guard, or send a request through the interceptor.</p>
      <button type="button" (click)="runGuard()">Run authGuard</button>
      <p>Guard result: <output data-testid="guard-result">{{ guardResult }}</output></p>
      <button type="button" (click)="sendRequest()">Send a request</button>
      <ul data-testid="interceptor-log">
        <li *ngFor="let r of records$ | async">{{ r.method }} {{ r.url }} with {{ r.tutorialHeader }}</li>
      </ul>
    </section>
  `,
})
export class FunctionalApisDemoComponent {
  private readonly injector = inject(EnvironmentInjector);
  private readonly router = inject(Router);
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);
  readonly records$ = inject(HttpActivityService).records$;
  guardResult = 'not run yet';

  /**
   * A guard needs an injection context to call inject(). The router provides
   * one; here EnvironmentInjector.runInContext() does (Angular 16 renames
   * this to runInInjectionContext()).
   */
  runGuard(): void {
    const route = {} as ActivatedRouteSnapshot;
    const state = { url: '/dashboard' } as RouterStateSnapshot;
    const result = this.injector.runInContext(() => authGuard(route, state));
    const who = this.auth.isSignedIn() ? 'signed in' : 'signed out';
    this.guardResult =
      result instanceof UrlTree ? `${who}: redirect to ${this.router.serializeUrl(result)}` : `${who}: allowed (${String(result)})`;
  }

  /** One GET through HttpClient, so apiInterceptor logs it. */
  sendRequest(): void {
    this.http.get('/api/products.json').subscribe({ error: () => undefined });
  }
}
