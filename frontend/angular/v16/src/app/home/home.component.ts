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
  { path: '/todos', title: 'Todos', summary: 'a store built on signal() and computed(), required inputs and self-closing tags' },
  { path: '/catalog', title: 'Catalog', summary: 'HttpClient with toSignal(), a cart store in signals and query params bound to @Input()' },
  { path: '/login', title: 'Sign in', summary: 'typed reactive forms, takeUntilDestroyed() and a session kept in a signal' },
  { path: '/dashboard', title: 'Dashboard', summary: 'a functional guard and statistics derived from a request with toSignal()' },
  { path: '/whats-new', title: "What's new", summary: 'live demos of what Angular 16 added' },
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
      The same five screens are built in every Angular version of this tutorial. In this one the
      state lives in signals, Angular 16's new reactive primitive (developer preview).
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
