/**
 * Root route table that lazy-loads each lesson, guards the dashboard and
 * redirects old shop URLs to the catalog with a redirect function.
 *
 * @author Animesh Kumar Dubey
 */
import { inject } from '@angular/core';
import { Router, Routes } from '@angular/router';

import { authGuard } from './auth/auth.guard';
import { HomeComponent } from './home/home.component';

/**
 * The route table. Every lesson is a lazily loaded standalone component;
 * `title` sets the browser tab title. The dashboard is protected by a
 * functional guard.
 *
 * Angular 18: `redirectTo` can be a function. It receives the matched route
 * (params, query params, data, ...) and runs in an injection context, so it
 * can build a UrlTree with inject(Router).
 */
export const routes: Routes = [
  { path: '', component: HomeComponent, title: 'Angular 18 tutorial' },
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
    // An old-style URL, /shop/toys, becomes /catalog?category=toys.
    // A string redirect could only reuse :category as a path segment.
    path: 'shop/:category',
    redirectTo: ({ params }) => inject(Router).createUrlTree(['/catalog'], { queryParams: { category: params['category'] } }),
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
