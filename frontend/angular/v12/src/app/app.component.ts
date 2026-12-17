/**
 * Root shell component with the lesson navigation and router outlet, which also
 * sets the document title from route data after each navigation.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, OnDestroy, VERSION } from '@angular/core';
import { Title } from '@angular/platform-browser';
import { ActivatedRouteSnapshot, NavigationEnd, Router } from '@angular/router';
import { Subscription } from 'rxjs';
import { filter } from 'rxjs/operators';

/** The document title suffix, e.g. "Todos · Angular 12 tutorial". */
export const TITLE_SUFFIX = `Angular ${VERSION.major} tutorial`;

/**
 * The shell: one `<nav>` with a link per lesson, and the routed page below it.
 *
 * It also keeps the document title in step with the route. Angular 12 has no
 * built-in way to do that, so it listens for NavigationEnd and reads the
 * deepest route's `data.title` (Angular 14 replaces this with `Route.title`).
 */
@Component({
  selector: 'app-root',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <header class="site-header">
      <span class="brand">Engineering tutorials · Angular {{ major }}</span>
      <nav aria-label="Lessons">
        <a routerLink="/" routerLinkActive="active" [routerLinkActiveOptions]="{ exact: true }">Home</a>
        <a routerLink="/todos" routerLinkActive="active">Todos</a>
        <a routerLink="/catalog" routerLinkActive="active">Catalog</a>
        <a routerLink="/login" routerLinkActive="active">Sign in</a>
        <a routerLink="/dashboard" routerLinkActive="active">Dashboard</a>
        <a routerLink="/whats-new" routerLinkActive="active">What's new</a>
      </nav>
    </header>
    <main>
      <router-outlet></router-outlet>
    </main>
  `,
})
export class AppComponent implements OnDestroy {
  /** The running Angular major ("12"), read from the framework itself. */
  readonly major = VERSION.major;
  private readonly subscription: Subscription;

  constructor(router: Router, title: Title) {
    this.subscription = router.events
      .pipe(filter((event): event is NavigationEnd => event instanceof NavigationEnd))
      .subscribe(() => {
        const page = deepestTitle(router.routerState.snapshot.root);
        title.setTitle(page ? `${page} · ${TITLE_SUFFIX}` : TITLE_SUFFIX);
      });
  }

  ngOnDestroy(): void {
    // The root component lives as long as the app, but tests create and
    // destroy it many times: never leave a router subscription behind.
    this.subscription.unsubscribe();
  }
}

/** The `data.title` of the most deeply nested active route, if any. */
export function deepestTitle(route: ActivatedRouteSnapshot): string | undefined {
  let found: string | undefined;
  for (let r: ActivatedRouteSnapshot | null = route; r; r = r.firstChild) {
    const title: unknown = r.data['title'];
    if (typeof title === 'string') found = title;
  }
  return found;
}
