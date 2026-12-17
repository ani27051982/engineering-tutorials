/**
 * Unit tests for dashboard.component.
 *
 * @author Animesh Kumar Dubey
 */
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';

import { AuthService } from '../../src/app/auth/auth.service';
import { DashboardComponent } from '../../src/app/dashboard/dashboard.component';
import { ORDERS_URL } from '../../src/app/dashboard/order.service';
import { button, byTestId, demoOrders, settle, text } from '../helpers';

describe('DashboardComponent', () => {
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
    TestBed.inject(AuthService).signIn('demo@example.com', 'Passw0rd!');
  });

  afterEach(() => http.verify());

  it('welcomes the user and shows the stats computed from the orders', async () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    const root: HTMLElement = fixture.nativeElement;
    expect(byTestId(root, 'welcome')?.textContent).toBe('Welcome, Demo User');
    expect(text(root)).toContain('Loading orders…');

    http.expectOne(ORDERS_URL).flush(demoOrders());
    await settle(fixture);
    expect(byTestId(root, 'stat-revenue')?.textContent).toBe('$1,080.82');
    expect(byTestId(root, 'stat-orders')?.textContent).toBe('12');
    expect(byTestId(root, 'stat-average')?.textContent).toBe('$90.06');
    expect(byTestId(root, 'stat-top-category')?.textContent).toBe('electronics');
    const rows = Array.from(root.querySelectorAll('[data-testid="category-row"]')).map((tr) =>
      Array.from(tr.querySelectorAll('td')).map((td) => td.textContent),
    );
    expect(rows).toEqual([
      ['electronics', '$609.95'],
      ['books', '$195.95'],
      ['kitchen', '$169.96'],
      ['toys', '$104.96'],
    ]);
  });

  it('shows None as top category when nothing is paid, and an alert on failure', async () => {
    const empty = TestBed.createComponent(DashboardComponent);
    empty.detectChanges();
    http.expectOne(ORDERS_URL).flush([]);
    await settle(empty);
    expect(byTestId(empty.nativeElement, 'stat-top-category')?.textContent).toBe('None');

    const failing = TestBed.createComponent(DashboardComponent);
    failing.detectChanges();
    http.expectOne(ORDERS_URL).error(new ProgressEvent('network'));
    await settle(failing);
    expect(failing.nativeElement.querySelector('[role="alert"]')?.textContent).toBe('Could not load orders');
  });

  it('signs out and goes to /login', async () => {
    const fixture = TestBed.createComponent(DashboardComponent);
    fixture.detectChanges();
    http.expectOne(ORDERS_URL).flush(demoOrders());
    const navigate = jest.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    button(fixture.nativeElement, 'Sign out').click();
    expect(TestBed.inject(AuthService).isSignedIn()).toBe(false);
    expect(navigate).toHaveBeenCalledWith('/login');
  });
});
