/**
 * Root routing NgModule that lazy-loads each lesson's feature module, guards
 * the dashboard with AuthGuard and sets page titles through route data.
 *
 * @author Animesh Kumar Dubey
 */
import { NgModule } from '@angular/core';
import { RouterModule, Routes } from '@angular/router';

import { AuthGuard } from './auth/auth.guard';
import { HomeComponent } from './home/home.component';

/**
 * Top-level routes. Every lesson is a lazy-loaded feature NgModule: the
 * `loadChildren` callback is a dynamic import(), so the CLI puts each lesson
 * in its own JavaScript chunk that is only downloaded when visited.
 *
 * `data.title` is read by AppComponent to set the document title (Angular 12
 * has no `title` property on routes; that arrives in 14).
 */
export const routes: Routes = [
  { path: '', component: HomeComponent, data: { title: 'Home' } },
  {
    path: 'todos',
    data: { title: 'Todos' },
    loadChildren: () => import('./todos/todos.module').then((m) => m.TodosModule),
  },
  {
    path: 'catalog',
    data: { title: 'Catalog' },
    loadChildren: () => import('./catalog/catalog.module').then((m) => m.CatalogModule),
  },
  {
    path: 'login',
    data: { title: 'Sign in' },
    loadChildren: () => import('./auth/auth.module').then((m) => m.AuthModule),
  },
  {
    path: 'dashboard',
    data: { title: 'Dashboard' },
    // A class guard, listed by its injection token.
    canActivate: [AuthGuard],
    loadChildren: () => import('./dashboard/dashboard.module').then((m) => m.DashboardModule),
  },
  {
    path: 'whats-new',
    data: { title: "What's new" },
    loadChildren: () => import('./whats-new/whats-new.module').then((m) => m.WhatsNewModule),
  },
  { path: '**', redirectTo: '' },
];

/** Registers the root routes once; feature modules use RouterModule.forChild(). */
@NgModule({
  imports: [RouterModule.forRoot(routes)],
  exports: [RouterModule],
})
export class AppRoutingModule {}
