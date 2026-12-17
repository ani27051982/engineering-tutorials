/**
 * Sign-in form component using an untyped reactive form and the shared
 * validation rules, opening the dashboard after a successful login.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, ChangeDetectorRef, Component } from '@angular/core';
import { FormControl, FormGroup } from '@angular/forms';
import { Router } from '@angular/router';

import { hasErrors, LoginErrors, validateLogin } from '../core/logic/auth';
import { AuthService } from './auth.service';

/** No field errors: what the form shows before the first submit. */
const NO_ERRORS: LoginErrors = { email: null, password: null };

/**
 * The sign-in form. Validation runs on submit with the shared validateLogin
 * rules (not Angular validators), so every framework in the tutorial shows
 * the same messages. `novalidate` stops the browser's own bubbles.
 */
@Component({
  selector: 'app-login',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Sign in</h1>
    <p class="muted">Demo account: demo@example.com / Passw0rd!</p>
    <form [formGroup]="form" (ngSubmit)="submit()" novalidate>
      <div class="form-row">
        <label for="email">Email</label>
        <input id="email" type="email" formControlName="email" autocomplete="username" [attr.aria-invalid]="!!errors.email" />
        <p class="error" data-testid="email-error" *ngIf="errors.email">{{ errors.email }}</p>
      </div>
      <div class="form-row">
        <label for="password">Password</label>
        <input id="password" type="password" formControlName="password" autocomplete="current-password" [attr.aria-invalid]="!!errors.password" />
        <p class="error" data-testid="password-error" *ngIf="errors.password">{{ errors.password }}</p>
      </div>
      <p role="alert" *ngIf="failed">Invalid email or password</p>
      <button type="submit">Sign in</button>
    </form>
  `,
})
export class LoginComponent {
  /**
   * Untyped (Angular 12): `form.value` is `any`, so `form.value.emial` would
   * compile and silently be undefined. Angular 14's typed forms fix this.
   */
  readonly form = new FormGroup({
    email: new FormControl(''),
    password: new FormControl(''),
  });
  errors: LoginErrors = NO_ERRORS;
  /** True after a well-formed but wrong email/password pair. */
  failed = false;

  constructor(
    private readonly auth: AuthService,
    private readonly router: Router,
    private readonly cdr: ChangeDetectorRef,
  ) {}

  submit(): void {
    const { email, password } = this.form.value;
    this.errors = validateLogin({ email, password });
    this.failed = false;
    if (hasErrors(this.errors)) return;

    this.auth.login(email, password).subscribe((user) => {
      if (user) {
        this.router.navigateByUrl('/dashboard');
      } else {
        this.failed = true;
        // A real backend answers later, outside the click handler, so tell
        // OnPush that this component has something new to show.
        this.cdr.markForCheck();
      }
    });
  }
}
