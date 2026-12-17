/**
 * Sign-in, the guard and the dashboard together: the session service, the
 * guard on the lazy dashboard route, and the orders loaded over HTTP.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';

import { AppHarness, startApp } from '../support/app-harness';
import { ORDERS } from '../support/demo-data';
import { alerts, allByTestId, button, byLabel, byTestId, heading, textOf, typeInto } from '../support/dom';

async function signIn(app: AppHarness, email: string, password: string): Promise<void> {
  typeInto(byLabel(app.root, 'Email'), email);
  typeInto(byLabel(app.root, 'Password'), password);
  await app.click(button(app.root, 'Sign in'));
}

async function flushOrders(app: AppHarness): Promise<void> {
  app.http.expectOne('/api/orders.json').flush(ORDERS);
  await app.settle();
}

describe('sign-in journey', () => {
  it('protects the dashboard', async () => {
    const app = await startApp('/dashboard');
    expect(app.path()).toBe('/login');
    expect(heading(app.root)).toBe('Sign in');
    app.http.expectNone('/api/orders.json');
  });

  it('shows field errors before checking credentials', async () => {
    const app = await startApp('/login');
    await signIn(app, 'not-an-email', 'short');
    expect(textOf(byTestId(app.root, 'email-error'))).toBe('Enter a valid email');
    expect(textOf(byTestId(app.root, 'password-error'))).toBe('Password must be at least 8 characters');
    expect(alerts(app.root)).toHaveLength(0);
    expect(app.path()).toBe('/login');
  });

  it('rejects wrong credentials', async () => {
    const app = await startApp('/login');
    await signIn(app, 'demo@example.com', 'WrongPass1');
    expect(alerts(app.root).map(textOf)).toEqual(['Invalid email or password']);
    expect(byTestId(app.root, 'email-error')).toBeNull();
    expect(byTestId(app.root, 'password-error')).toBeNull();
    expect(sessionStorage.getItem('tutorial.user')).toBeNull();
  });

  it('signs in, shows stats, survives a reload and signs out', async () => {
    let app = await startApp('/login');
    await signIn(app, '  DEMO@example.com ', 'Passw0rd!');
    expect(app.path()).toBe('/dashboard');
    await flushOrders(app);
    expect(textOf(byTestId(app.root, 'welcome'))).toBe('Welcome, Demo User');
    expect(textOf(byTestId(app.root, 'stat-revenue'))).toBe('$1,080.82');
    expect(textOf(byTestId(app.root, 'stat-orders'))).toBe('12');
    expect(textOf(byTestId(app.root, 'stat-average'))).toBe('$90.06');
    expect(textOf(byTestId(app.root, 'stat-top-category'))).toBe('electronics');
    const rows = allByTestId(app.root, 'category-row');
    expect(rows).toHaveLength(4);
    expect(textOf(rows[0])).toContain('electronics');
    expect(textOf(rows[0])).toContain('$609.95');

    // A reload: a brand-new app instance that only shares sessionStorage.
    TestBed.resetTestingModule();
    app = await startApp('/dashboard');
    await flushOrders(app);
    expect(textOf(byTestId(app.root, 'welcome'))).toBe('Welcome, Demo User');

    await app.click(button(app.root, 'Sign out'));
    expect(app.path()).toBe('/login');
    expect(sessionStorage.getItem('tutorial.user')).toBeNull();
    await app.navigate('/dashboard');
    expect(app.path()).toBe('/login');
  });
});
