/**
 * Lazy dashboard route array that maps the empty path to the dashboard page
 * with its title.
 *
 * @author Animesh Kumar Dubey
 */
import { Routes } from '@angular/router';

import { DashboardComponent } from './dashboard.component';

/**
 * The dashboard lesson's routes. app.routes.ts guards the parent route with
 * authGuard, so the guard runs before this file is even downloaded.
 */
export const DASHBOARD_ROUTES: Routes = [{ path: '', title: 'Dashboard', component: DashboardComponent }];
