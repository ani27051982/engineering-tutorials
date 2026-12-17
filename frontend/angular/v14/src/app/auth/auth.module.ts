/**
 * Lazy feature NgModule for the sign-in lesson that declares the login page on
 * its empty child route.
 *
 * @author Animesh Kumar Dubey
 */
import { NgModule } from '@angular/core';
import { RouterModule } from '@angular/router';

import { SharedModule } from '../shared/shared.module';
import { LoginComponent } from './login.component';

/**
 * The sign-in page. AuthService and AuthGuard are `providedIn: 'root'`, not
 * provided here: the guard runs before this lazy module (or the dashboard's)
 * is loaded, so they must live in the root injector.
 */
@NgModule({
  declarations: [LoginComponent],
  imports: [SharedModule, RouterModule.forChild([{ path: '', component: LoginComponent }])],
})
export class AuthModule {}
