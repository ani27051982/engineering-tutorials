/**
 * Standalone sign-in form component with a typed reactive form that validates
 * with shared rules and opens the dashboard on success.
 *
 * @author Animesh Kumar Dubey
 */
import { NgIf } from '@angular/common';
import { ChangeDetectionStrategy, ChangeDetectorRef, Component, inject } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';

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
  standalone: true,
  imports: [ReactiveFormsModule, NgIf],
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
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly cdr = inject(ChangeDetectorRef);

  /**
   * Typed reactive forms. NonNullableFormBuilder makes every
   * control a FormControl<string> that resets to '' (never null), so
   * `form.getRawValue()` is `{ email: string; password: string }` and a typo
   * such as `form.controls.emial` is a compile error.
   */
  readonly form = inject(NonNullableFormBuilder).group({ email: '', password: '' });
  errors: LoginErrors = NO_ERRORS;
  /** True after a well-formed but wrong email/password pair. */
  failed = false;

  /** Validates with the shared rules, then signs in and opens the dashboard. */
  async submit(): Promise<void> {
    const { email, password } = this.form.getRawValue();
    this.errors = validateLogin({ email, password });
    this.failed = false;
    if (hasErrors(this.errors)) return;

    const user = await firstValueFrom(this.auth.login(email, password));
    if (user) {
      await this.router.navigateByUrl('/dashboard');
    } else {
      this.failed = true;
      // We are past the first `await`, outside the click handler, so tell
      // OnPush that this component has something new to show.
      this.cdr.markForCheck();
    }
  }
}
