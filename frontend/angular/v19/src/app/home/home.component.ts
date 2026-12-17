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
  { path: '/todos', title: 'Todos', summary: 'standalone-by-default components with stable input(), output() and model()' },
  { path: '/catalog', title: 'Catalog', summary: 'rxResource() for the request and linkedSignal() for the URL-driven category' },
  { path: '/login', title: 'Sign in', summary: 'typed reactive forms, form events and a functional guard' },
  { path: '/dashboard', title: 'Dashboard', summary: 'orders loaded with rxResource(), stats in computed(), a deferred table' },
  { path: '/whats-new', title: "What's new", summary: 'live demos of what Angular 19 added' },
];

/** The home page: names the version and links to every lesson. */
@Component({
  selector: 'app-home',
  imports: [RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Angular {{ major }} tutorial</h1>
    <p>
      The same five screens are built in every Angular version of this tutorial. This one loads its data with
      resources, derives editable state with linkedSignal(), and runs without zone.js.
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
