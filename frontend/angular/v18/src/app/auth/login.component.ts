/**
 * Sign-in form component with a typed reactive form that hides the failure
 * alert using the form's unified control.events stream.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, FormGroup, ReactiveFormsModule, ValueChangeEvent } from '@angular/forms';
import { Router } from '@angular/router';
import { filter } from 'rxjs';

import { LoginErrors, hasErrors, validateLogin } from '../core/logic/auth';
import { AuthService } from './auth.service';

const NO_ERRORS: LoginErrors = { email: null, password: null };

/**
 * The sign-in form. Validation is the shared validateLogin(), run on submit
 * (the form has `novalidate`, so the browser does not validate first).
 * `@if (...; as message)` renders an error only when there is one, which is
 * what the contract asks for ("render nothing when valid").
 */
@Component({
  selector: 'app-login',
  standalone: true,
  imports: [ReactiveFormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Sign in</h1>
    <form [formGroup]="form" (ngSubmit)="submit()" novalidate>
      <div class="form-row">
        <label for="email">Email</label>
        <input id="email" type="email" formControlName="email" autocomplete="username" />
        @if (errors().email; as message) {
          <p class="error" data-testid="email-error">{{ message }}</p>
        }
      </div>
      <div class="form-row">
        <label for="password">Password</label>
        <input id="password" type="password" formControlName="password" autocomplete="current-password" />
        @if (errors().password; as message) {
          <p class="error" data-testid="password-error">{{ message }}</p>
        }
      </div>
      @if (failed()) {
        <p role="alert">Invalid email or password</p>
      }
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
    // control.events (Angular 18) is one stream of every state change:
    // ValueChangeEvent, StatusChangeEvent, TouchedChangeEvent,
    // PristineChangeEvent, FormSubmittedEvent and FormResetEvent. Here: any
    // edit hides the "Invalid email or password" alert.
    this.form.events
      .pipe(
        filter((event) => event instanceof ValueChangeEvent),
        takeUntilDestroyed(),
      )
      .subscribe(() => this.failed.set(false));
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
