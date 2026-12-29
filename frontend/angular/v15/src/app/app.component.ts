/**
 * Standalone root shell component with the lesson navigation links, marked with
 * ariaCurrentWhenActive, and the router outlet.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, VERSION } from '@angular/core';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';

/**
 * The shell: one `<nav>` with a link per lesson, and the routed page below it.
 *
 * A standalone component lists what its template uses in `imports`, so the
 * router directives are imported one by one instead of via RouterModule.
 */
@Component({
  selector: 'app-root',
  standalone: true,
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <header class="site-header">
      <span class="brand">Engineering tutorials · Angular {{ major }}</span>
      <!-- ariaCurrentWhenActive (Angular 14+) sets aria-current on the active link. -->
      <nav aria-label="Lessons">
        <a routerLink="/" routerLinkActive="active" [routerLinkActiveOptions]="{ exact: true }" ariaCurrentWhenActive="page">Home</a>
        <a routerLink="/todos" routerLinkActive="active" ariaCurrentWhenActive="page">Todos</a>
        <a routerLink="/catalog" routerLinkActive="active" ariaCurrentWhenActive="page">Catalog</a>
        <a routerLink="/login" routerLinkActive="active" ariaCurrentWhenActive="page">Sign in</a>
        <a routerLink="/dashboard" routerLinkActive="active" ariaCurrentWhenActive="page">Dashboard</a>
        <a routerLink="/whats-new" routerLinkActive="active" ariaCurrentWhenActive="page">What's new</a>
      </nav>
    </header>
    <main>
      <router-outlet />
    </main>
  `,
})
export class AppComponent {
  /** The running Angular major ("15"), read from the framework itself. */
  readonly major = VERSION.major;
}
