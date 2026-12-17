/**
 * Root routing NgModule that lazy-loads lesson modules, loads the standalone
 * What's new page with loadComponent, and sets route titles.
 *
 * @author Animesh Kumar Dubey
 */
import { NgModule } from '@angular/core';
import { RouterModule, Routes } from '@angular/router';

import { AuthGuard } from './auth/auth.guard';
import { HomeComponent } from './home/home.component';

/**
 * Top-level routes. The lessons are lazy-loaded feature NgModules
 * (`loadChildren`), except What's new: a standalone component loaded
 * directly with `loadComponent`, new in Angular 14 (developer preview).
 *
 * `title` (new in Angular 14) sets the document title on navigation;
 * TutorialTitleStrategy adds the " · Angular 14 tutorial" suffix.
 */
export const routes: Routes = [
  { path: '', component: HomeComponent, title: 'Home' },
  {
    path: 'todos',
    title: 'Todos',
    loadChildren: () => import('./todos/todos.module').then((m) => m.TodosModule),
  },
  {
    path: 'catalog',
    title: 'Catalog',
    loadChildren: () => import('./catalog/catalog.module').then((m) => m.CatalogModule),
  },
  {
    path: 'login',
    title: 'Sign in',
    loadChildren: () => import('./auth/auth.module').then((m) => m.AuthModule),
  },
  {
    path: 'dashboard',
    title: 'Dashboard',
    canActivate: [AuthGuard],
    loadChildren: () => import('./dashboard/dashboard.module').then((m) => m.DashboardModule),
  },
  {
    path: 'whats-new',
    title: "What's new",
    // No NgModule in between: the router loads the standalone component itself.
    loadComponent: () => import('./whats-new/whats-new.component').then((m) => m.WhatsNewComponent),
  },
  { path: '**', redirectTo: '' },
];

/** Registers the root routes once; feature modules use RouterModule.forChild(). */
@NgModule({
  imports: [RouterModule.forRoot(routes)],
  exports: [RouterModule],
})
export class AppRoutingModule {}
