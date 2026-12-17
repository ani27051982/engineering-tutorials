/**
 * Unit tests for login.component.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';

import { AuthService } from '../../src/app/auth/auth.service';
import { LoginComponent } from '../../src/app/auth/login.component';
import { button, byLabel, byTestId, settle, typeInto } from '../helpers';

describe('LoginComponent', () => {
  beforeEach(() => TestBed.configureTestingModule({ providers: [provideRouter([])] }));

  async function render() {
    const fixture = TestBed.createComponent(LoginComponent);
    await settle(fixture);
    const root: HTMLElement = fixture.nativeElement;
    const fill = async (email: string, password: string) => {
      typeInto(byLabel(root, 'Email'), email);
      typeInto(byLabel(root, 'Password'), password);
      button(root, 'Sign in').click();
      await settle(fixture);
    };
    return { fixture, root, fill };
  }

  it('uses a novalidate form with typed email and password inputs', async () => {
    const { root } = await render();
    expect(root.querySelector('form')?.hasAttribute('novalidate')).toBe(true);
    expect(byLabel(root, 'Email').type).toBe('email');
    expect(byLabel(root, 'Password').type).toBe('password');
    expect(byTestId(root, 'email-error')).toBeNull();
    expect(byTestId(root, 'password-error')).toBeNull();
  });

  it('shows field errors and does not try to sign in', async () => {
    const { root, fill } = await render();
    const signIn = jest.spyOn(TestBed.inject(AuthService), 'signIn');
    await fill('not-an-email', 'short');
    expect(byTestId(root, 'email-error')?.textContent).toBe('Enter a valid email');
    expect(byTestId(root, 'password-error')?.textContent).toBe('Password must be at least 8 characters');
    expect(signIn).not.toHaveBeenCalled();
  });

  it('shows an alert for wrong credentials and hides it when the user edits the form', async () => {
    const { root, fill, fixture } = await render();
    await fill('demo@example.com', 'WrongPass1');
    expect(root.querySelector('[role="alert"]')?.textContent).toBe('Invalid email or password');
    typeInto(byLabel(root, 'Password'), 'WrongPass12');
    await settle(fixture);
    expect(root.querySelector('[role="alert"]')).toBeNull();
  });

  it('signs in and navigates to the dashboard', async () => {
    const { fill } = await render();
    const navigate = jest.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    await fill('  DEMO@example.com ', 'Passw0rd!');
    expect(navigate).toHaveBeenCalledWith('/dashboard');
    expect(TestBed.inject(AuthService).user()?.name).toBe('Demo User');
  });
});
