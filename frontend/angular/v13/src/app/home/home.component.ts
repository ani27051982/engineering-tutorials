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
  { path: '/todos', title: 'Todos', summary: 'a feature NgModule, reactive forms and a store service with a BehaviorSubject' },
  { path: '/catalog', title: 'Catalog', summary: 'HttpClient behind a service, a class interceptor and combineLatest for filters' },
  { path: '/login', title: 'Sign in', summary: 'untyped reactive forms, RxJS 7 firstValueFrom, a session service and a class-based CanActivate guard' },
  { path: '/dashboard', title: 'Dashboard', summary: 'a guarded lazy module that loads orders and derives statistics' },
  { path: '/whats-new', title: "What's new", summary: 'live demos of the features Angular 13 introduced' },
];

/** The home page: names the version and links to every lesson. */
@Component({
  selector: 'app-home',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Angular {{ major }} tutorial</h1>
    <p>
      The same five screens are built in every Angular version of this tutorial. This one is
      NgModule-based throughout: a root AppModule, a SharedModule and one lazy-loaded feature module
      per lesson.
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
