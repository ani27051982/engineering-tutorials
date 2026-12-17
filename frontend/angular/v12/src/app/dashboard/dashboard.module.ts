/**
 * Lazy feature NgModule for the dashboard lesson that declares the dashboard
 * page on its empty child route.
 *
 * @author Animesh Kumar Dubey
 */
import { NgModule } from '@angular/core';
import { RouterModule } from '@angular/router';

import { SharedModule } from '../shared/shared.module';
import { DashboardComponent } from './dashboard.component';

/** The Dashboard lesson; AppRoutingModule guards the route that loads it. */
@NgModule({
  declarations: [DashboardComponent],
  imports: [SharedModule, RouterModule.forChild([{ path: '', component: DashboardComponent }])],
})
export class DashboardModule {}
