/**
 * Unit tests for login.component.
 *
 * @author Animesh Kumar Dubey
 */
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { RouterTestingModule } from '@angular/router/testing';

import { AuthService } from '../../src/app/auth/auth.service';
import { LoginComponent } from '../../src/app/auth/login.component';
import { SharedModule } from '../../src/app/shared/shared.module';
import { alerts, button, byLabel, byTestId, textOf, typeInto } from '../support/dom';

describe('LoginComponent', () => {
  let fixture: ComponentFixture<LoginComponent>;
  let navigate: jest.SpyInstance;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [SharedModule, RouterTestingModule],
      declarations: [LoginComponent],
    });
    navigate = jest.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    fixture = TestBed.createComponent(LoginComponent);
    fixture.detectChanges();
  });

  /** Submits and waits: submit() is async (it awaits firstValueFrom). */
  async function submit(email: string, password: string): Promise<void> {
    typeInto(byLabel(fixture, 'Email'), email);
    typeInto(byLabel(fixture, 'Password'), password);
    button(fixture, 'Sign in').click();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  it('renders an email and a password field in a novalidate form', () => {
    expect(byLabel(fixture, 'Email').type).toBe('email');
    expect(byLabel(fixture, 'Password').type).toBe('password');
    expect((fixture.nativeElement as HTMLElement).querySelector('form')!.hasAttribute('novalidate')).toBe(true);
    expect(byTestId(fixture, 'email-error')).toBeNull();
    expect(byTestId(fixture, 'password-error')).toBeNull();
  });

  it('shows the required messages for an empty form', async () => {
    await submit('', '');
    expect(textOf(byTestId(fixture, 'email-error'))).toBe('Email is required');
    expect(textOf(byTestId(fixture, 'password-error'))).toBe('Password is required');
    expect(navigate).not.toHaveBeenCalled();
  });

  it('shows one alert for wrong credentials', async () => {
    await submit('demo@example.com', 'WrongPass1');
    expect(alerts(fixture).map(textOf)).toEqual(['Invalid email or password']);
    expect(navigate).not.toHaveBeenCalled();
  });

  it('signs in and goes to the dashboard', async () => {
    await submit('demo@example.com', 'Passw0rd!');
    expect(TestBed.inject(AuthService).currentUser?.name).toBe('Demo User');
    expect(navigate).toHaveBeenCalledWith('/dashboard');
  });

  it('clears the field errors once the input is fixed', async () => {
    await submit('nope', 'short');
    await submit('demo@example.com', 'WrongPass1');
    expect(byTestId(fixture, 'email-error')).toBeNull();
    expect(byTestId(fixture, 'password-error')).toBeNull();
  });
});
