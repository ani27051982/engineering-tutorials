/**
 * Root shell component that renders the lesson navigation and router outlet,
 * leaving document titles to the router's title strategy.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, VERSION } from '@angular/core';

/**
 * The shell: one `<nav>` with a link per lesson, and the routed page below it.
 *
 * In Angular 12 and 13 this component also listened to the router to set
 * the document title; Angular 14's `Route.title` and TitleStrategy do that
 * now, so the shell is only a template.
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
export class AppComponent {
  /** The running Angular major ("14"), read from the framework itself. */
  readonly major = VERSION.major;
}
