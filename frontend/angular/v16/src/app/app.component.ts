/**
 * Root shell component with the lesson navigation, a loading indicator driven
 * by the HTTP activity signal, and the router outlet.
 *
 * @author Animesh Kumar Dubey
 */
import { NgIf } from '@angular/common';
import { ChangeDetectionStrategy, Component, VERSION, inject } from '@angular/core';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';

import { HttpActivity } from './core/http/http-activity';

/**
 * The shell: a `<nav>` with one link per lesson, a request indicator, and
 * the routed page below it.
 */
@Component({
  selector: 'app-root',
  standalone: true,
  imports: [NgIf, RouterOutlet, RouterLink, RouterLinkActive],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <header class="site-header">
      <span class="brand">Engineering tutorials · Angular {{ major }}</span>
      <nav aria-label="Lessons">
        <a routerLink="/" routerLinkActive="active" [routerLinkActiveOptions]="{ exact: true }" ariaCurrentWhenActive="page">Home</a>
        <a routerLink="/todos" routerLinkActive="active" ariaCurrentWhenActive="page">Todos</a>
        <a routerLink="/catalog" routerLinkActive="active" ariaCurrentWhenActive="page">Catalog</a>
        <a routerLink="/login" routerLinkActive="active" ariaCurrentWhenActive="page">Sign in</a>
        <a routerLink="/dashboard" routerLinkActive="active" ariaCurrentWhenActive="page">Dashboard</a>
        <a routerLink="/whats-new" routerLinkActive="active" ariaCurrentWhenActive="page">What's new</a>
      </nav>
      <!-- Reading a signal in an OnPush template: the view updates when it changes. -->
      <span class="busy" *ngIf="activity.pending() > 0" aria-hidden="true">loading…</span>
    </header>
    <main>
      <!-- Self-closing tags for components (Angular 15.1+, highlighted in the v16 release). -->
      <router-outlet />
    </main>
  `,
})
export class AppComponent {
  /** The running Angular major ("16"), read from the framework itself. */
  readonly major = VERSION.major;
  /** In-flight HTTP requests, counted by the functional interceptor. */
  readonly activity = inject(HttpActivity);
}
