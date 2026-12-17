/**
 * Standalone sign-in form component keeping errors in signals and clearing the
 * failure alert on edits through takeUntilDestroyed.
 *
 * @author Animesh Kumar Dubey
 */
import { NgIf } from '@angular/common';
import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { Router } from '@angular/router';

import { LoginErrors, hasErrors, validateLogin } from '../core/logic/auth';
import { AuthService } from './auth.service';

const NO_ERRORS: LoginErrors = { email: null, password: null };

/**
 * The sign-in form. Validation is the shared validateLogin(), run on submit
 * (the form has `novalidate`, so the browser does not validate first).
 */
@Component({
  selector: 'app-login',
  standalone: true,
  imports: [NgIf, ReactiveFormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Sign in</h1>
    <form [formGroup]="form" (ngSubmit)="submit()" novalidate>
      <div class="form-row">
        <label for="email">Email</label>
        <input id="email" type="email" formControlName="email" autocomplete="username" />
        <p *ngIf="errors().email" class="error" data-testid="email-error">{{ errors().email }}</p>
      </div>
      <div class="form-row">
        <label for="password">Password</label>
        <input id="password" type="password" formControlName="password" autocomplete="current-password" />
        <p *ngIf="errors().password" class="error" data-testid="password-error">{{ errors().password }}</p>
      </div>
      <p *ngIf="failed()" role="alert">Invalid email or password</p>
      <button type="submit">Sign in</button>
    </form>
    <p class="muted">Demo account: demo&#64;example.com / Passw0rd!</p>
  `,
})
export class LoginComponent {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  /** Typed form: getRawValue() is { email: string; password: string }. */
  readonly form = new FormGroup({
    email: new FormControl('', { nonNullable: true }),
    password: new FormControl('', { nonNullable: true }),
  });
  /** Field errors from the last submit. */
  readonly errors = signal<LoginErrors>(NO_ERRORS);
  /** True after valid-looking but wrong credentials. */
  readonly failed = signal(false);

  constructor() {
    // takeUntilDestroyed() (new in 16) ends the subscription when this
    // component is destroyed. Called in the constructor it finds DestroyRef
    // by itself; elsewhere pass one in: takeUntilDestroyed(this.destroyRef).
    this.form.valueChanges.pipe(takeUntilDestroyed()).subscribe(() => this.failed.set(false));
  }

  /** Validates, then signs in and goes to the dashboard. */
  submit(): void {
    const value = this.form.getRawValue();
    const errors = validateLogin(value);
    this.errors.set(errors);
    if (hasErrors(errors)) return;
    if (this.auth.signIn(value.email, value.password)) {
      void this.router.navigateByUrl('/dashboard');
    } else {
      this.failed.set(true);
    }
  }
}
