/**
 * Home page component that names the running Angular version and links to each
 * lesson with a short summary.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, VERSION } from '@angular/core';

/** One line on the home page: a lesson and what it teaches. */
export interface Lesson {
  path: string;
  title: string;
  summary: string;
}

/** The lessons, in the order a learner should read them. */
export const LESSONS: Lesson[] = [
  { path: '/todos', title: 'Todos', summary: 'a feature NgModule, a typed non-nullable FormControl and a store service with a BehaviorSubject' },
  { path: '/catalog', title: 'Catalog', summary: 'HttpClient behind a service, a class interceptor and a typed filter form combined with combineLatest' },
  { path: '/login', title: 'Sign in', summary: 'typed reactive forms (NonNullableFormBuilder), a session service and a guard using inject()' },
  { path: '/dashboard', title: 'Dashboard', summary: 'a guarded lazy module that loads orders and derives statistics' },
  { path: '/whats-new', title: "What's new", summary: 'live demos of the features Angular 14 introduced' },
];

/** The home page: names the version and links to every lesson. */
@Component({
  selector: 'app-home',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Angular {{ major }} tutorial</h1>
    <p>
      The same five screens are built in every Angular version of this tutorial. This one is still
      NgModule-based, with the first standalone pieces mixed in: the What's new page and the money
      pipe.
    </p>
    <ul class="lessons">
      <li *ngFor="let lesson of lessons">
        <a [routerLink]="lesson.path">{{ lesson.title }}</a>: {{ lesson.summary }}
      </li>
    </ul>
  `,
})
export class HomeComponent {
  readonly major = VERSION.major;
  readonly lessons = LESSONS;
}
