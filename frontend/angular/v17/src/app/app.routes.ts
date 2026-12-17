/**
 * Root route table that lazy-loads each standalone lesson component, sets page
 * titles and guards the dashboard with authGuard.
 *
 * @author Animesh Kumar Dubey
 */
import { Routes } from '@angular/router';

import { authGuard } from './auth/auth.guard';
import { HomeComponent } from './home/home.component';

/**
 * The route table. Every lesson is a lazily loaded standalone component;
 * `title` sets the browser tab title. The dashboard is protected by a
 * functional guard.
 */
export const routes: Routes = [
  { path: '', component: HomeComponent, title: 'Angular 17 tutorial' },
  {
    path: 'todos',
    title: 'Todos',
    loadComponent: () => import('./todos/todos.component').then((m) => m.TodosComponent),
  },
  {
    path: 'catalog',
    title: 'Catalog',
    loadComponent: () => import('./catalog/catalog.component').then((m) => m.CatalogComponent),
  },
  {
    path: 'login',
    title: 'Sign in',
    loadComponent: () => import('./auth/login.component').then((m) => m.LoginComponent),
  },
  {
    path: 'dashboard',
    title: 'Dashboard',
    canActivate: [authGuard],
    loadComponent: () => import('./dashboard/dashboard.component').then((m) => m.DashboardComponent),
  },
  {
    path: 'whats-new',
    title: "What's new",
    loadComponent: () => import('./whats-new/whats-new.component').then((m) => m.WhatsNewComponent),
  },
  { path: '**', redirectTo: '' },
];
