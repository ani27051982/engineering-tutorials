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
  { path: '/todos', title: 'Todos', summary: 'built-in control flow, input.required(), output() and a model() filter' },
  { path: '/catalog', title: 'Catalog', summary: 'HttpClient with toSignal(), two-way binding to signals and a query-param input()' },
  { path: '/login', title: 'Sign in', summary: 'typed reactive forms, @if for errors and a functional guard' },
  { path: '/dashboard', title: 'Dashboard', summary: 'a deferrable view (@defer) for the category table' },
  { path: '/whats-new', title: "What's new", summary: 'live demos of what Angular 17 added' },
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
      The same five screens are built in every Angular version of this tutorial. This one uses Angular 17's
      built-in control flow everywhere: no *ngIf, no *ngFor.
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
