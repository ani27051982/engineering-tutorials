/**
 * Unit tests for dashboard.component.
 *
 * @author Animesh Kumar Dubey
 */
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { RouterTestingModule } from '@angular/router/testing';
import { Observable, of, throwError } from 'rxjs';

import { AuthService } from '../../src/app/auth/auth.service';
import { Order } from '../../src/app/core/logic/dashboard';
import { DashboardComponent } from '../../src/app/dashboard/dashboard.component';
import { OrderService } from '../../src/app/dashboard/order.service';
import { SharedModule } from '../../src/app/shared/shared.module';
import { ORDERS } from '../support/demo-data';
import { alerts, allByTestId, button, byTestId, textOf } from '../support/dom';

function create(orders: Observable<Order[]>): ComponentFixture<DashboardComponent> {
  TestBed.configureTestingModule({
    imports: [SharedModule, RouterTestingModule],
    declarations: [DashboardComponent],
    providers: [{ provide: OrderService, useValue: { getOrders: () => orders } }],
  });
  TestBed.inject(AuthService).login('demo@example.com', 'Passw0rd!').subscribe();
  const fixture = TestBed.createComponent(DashboardComponent);
  fixture.detectChanges();
  return fixture;
}

describe('DashboardComponent', () => {
  it('welcomes the user and shows the statistics', () => {
    const fixture = create(of(ORDERS));
    expect(textOf(byTestId(fixture, 'welcome'))).toBe('Welcome, Demo User');
    expect(textOf(byTestId(fixture, 'stat-revenue'))).toBe('$1,080.82');
    expect(textOf(byTestId(fixture, 'stat-orders'))).toBe('12');
    expect(textOf(byTestId(fixture, 'stat-average'))).toBe('$90.06');
    expect(textOf(byTestId(fixture, 'stat-top-category'))).toBe('electronics');
    const cells = allByTestId(fixture, 'category-row').map((row) => Array.from(row.querySelectorAll('td')).map(textOf));
    expect(cells).toEqual([
      ['electronics', '$609.95'],
      ['books', '$195.95'],
      ['kitchen', '$169.96'],
      ['toys', '$104.96'],
    ]);
  });

  it('shows None as the top category when nothing is paid', () => {
    const fixture = create(of([]));
    expect(textOf(byTestId(fixture, 'stat-top-category'))).toBe('None');
    expect(textOf(byTestId(fixture, 'stat-revenue'))).toBe('$0.00');
  });

  it('shows an alert when the orders cannot be loaded', () => {
    const fixture = create(throwError(() => new Error('offline')));
    expect(alerts(fixture).map(textOf)).toEqual(['Could not load orders']);
  });

  it('signs out and goes to the sign-in page', () => {
    const fixture = create(of(ORDERS));
    const navigate = jest.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    button(fixture, 'Sign out').click();
    expect(TestBed.inject(AuthService).isSignedIn()).toBe(false);
    expect(navigate).toHaveBeenCalledWith('/login');
  });
});
