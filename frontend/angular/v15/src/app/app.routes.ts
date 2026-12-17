/**
 * Root route table that lazy-loads standalone components and route arrays,
 * guards the dashboard with a functional guard, and sets titles.
 *
 * @author Animesh Kumar Dubey
 */
import { Routes } from '@angular/router';

import { authGuard } from './auth/auth.guard';
import { HomeComponent } from './home/home.component';

/**
 * Every lesson is lazy-loaded. A standalone component is loaded directly with
 * `loadComponent`; a lesson with its own child routes or providers exports a
 * `Routes` array that `loadChildren` loads. No feature NgModules anywhere.
 *
 * `title` sets the page title (Angular 14+); TutorialTitleStrategy adds the
 * " · Angular 15 tutorial" suffix.
 */
export const routes: Routes = [
  { path: '', component: HomeComponent, title: 'Home' },
  {
    path: 'todos',
    title: 'Todos',
    loadComponent: () => import('./todos/todos.component').then((m) => m.TodosComponent),
  },
  {
    path: 'catalog',
    // A lazy Routes array (not an NgModule) with its own providers.
    loadChildren: () => import('./catalog/catalog.routes').then((m) => m.CATALOG_ROUTES),
  },
  {
    path: 'login',
    title: 'Sign in',
    loadComponent: () => import('./auth/login.component').then((m) => m.LoginComponent),
  },
  {
    path: 'dashboard',
    // A functional guard: a plain function, listed like a class guard was.
    canActivate: [authGuard],
    loadChildren: () => import('./dashboard/dashboard.routes').then((m) => m.DASHBOARD_ROUTES),
  },
  {
    path: 'whats-new',
    title: "What's new",
    // Angular 15 unwraps default exports: no `.then((m) => m.WhatsNewComponent)`.
    loadComponent: () => import('./whats-new/whats-new.component'),
  },
  { path: '**', redirectTo: '' },
];
