/**
 * Home page component that names the running Angular version and links to each
 * lesson with a short summary.
 *
 * @author Animesh Kumar Dubey
 */
import { NgFor } from '@angular/common';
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
  { path: '/todos', title: 'Todos', summary: 'a standalone component, a typed reactive form and a store service with a BehaviorSubject' },
  { path: '/catalog', title: 'Catalog', summary: 'HttpClient with a functional interceptor, typed reactive filters and route-level providers' },
  { path: '/login', title: 'Sign in', summary: 'typed reactive forms, a session service and a functional guard' },
  { path: '/dashboard', title: 'Dashboard', summary: 'a guarded lazy route that loads orders and derives statistics' },
  { path: '/whats-new', title: "What's new", summary: 'live demos of the features Angular 15 introduced' },
];

/** The home page: names the version and links to every lesson. */
@Component({
  selector: 'app-home',
  standalone: true,
  imports: [NgFor, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Angular {{ major }} tutorial</h1>
    <p>
      The same five screens are built in every Angular version of this tutorial. This one is fully
      standalone: no NgModule is left in the app.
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
