/**
 * Home page component that names the running Angular version and links to each
 * lesson with a short summary.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, VERSION } from '@angular/core';
import { RouterLink } from '@angular/router';

/** One line on the home page: a lesson and what it teaches. */
export interface Lesson {
  path: string;
  title: string;
  summary: string;
}

/** The lessons, in the order a learner should read them. */
export const LESSONS: Lesson[] = [
  { path: '/todos', title: 'Todos', summary: 'signal state rendered without zone.js, and an <ng-content> fallback' },
  { path: '/catalog', title: 'Catalog', summary: 'HttpClient with toSignal(), @let in the template and a redirect function' },
  { path: '/login', title: 'Sign in', summary: 'typed reactive forms and the unified form events stream (control.events)' },
  { path: '/dashboard', title: 'Dashboard', summary: '@let for the loaded stats and a deferred category table' },
  { path: '/whats-new', title: "What's new", summary: 'live demos of what Angular 18 added' },
];

/** The home page: names the version and links to every lesson. */
@Component({
  selector: 'app-home',
  standalone: true,
  imports: [RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Angular {{ major }} tutorial</h1>
    <p>
      The same five screens are built in every Angular version of this tutorial. This one runs without
      zone.js: every piece of state is a signal, and Angular's zoneless change detection does the rest.
    </p>
    <ul class="lessons">
      @for (lesson of lessons; track lesson.path) {
        <li><a [routerLink]="lesson.path">{{ lesson.title }}</a>: {{ lesson.summary }}</li>
      }
    </ul>
  `,
})
export class HomeComponent {
  readonly major = VERSION.major;
  readonly lessons = LESSONS;
}
