/**
 * Dashboard page component that greets the signed-in user, shows order
 * statistics with loading and error states, and offers sign-out.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component } from '@angular/core';
import { Router } from '@angular/router';
import { Observable } from 'rxjs';
import { map } from 'rxjs/operators';

import { computeStats, DashboardStats } from '../core/logic/dashboard';
import { LoadState, toLoadState } from '../shared/load-state';
import { AuthService } from '../auth/auth.service';
import { OrderService } from './order.service';

/**
 * The signed-in dashboard. AuthGuard has already checked that someone is
 * signed in before this lazy module was even loaded; this component just
 * reads the user and turns the orders into statistics with computeStats().
 */
@Component({
  selector: 'app-dashboard',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Dashboard</h1>
    <p *ngIf="user$ | async as user" data-testid="welcome">Welcome, {{ user.name }}</p>

    <ng-container *ngIf="stats$ | async as state">
      <p *ngIf="state.loading">Loading orders…</p>
      <p *ngIf="state.error" role="alert">Could not load orders</p>
      <ng-container *ngIf="state.data as stats">
        <dl class="stats">
          <div><dt>Revenue</dt><dd data-testid="stat-revenue">{{ stats.revenueCents | money }}</dd></div>
          <div><dt>Paid orders</dt><dd data-testid="stat-orders">{{ stats.paidCount }}</dd></div>
          <div><dt>Average order</dt><dd data-testid="stat-average">{{ stats.averageOrderCents | money }}</dd></div>
          <div><dt>Top category</dt><dd data-testid="stat-top-category">{{ stats.topCategory ?? 'None' }}</dd></div>
        </dl>
        <table>
          <caption class="muted">Revenue by category (paid orders only)</caption>
          <thead><tr><th scope="col">Category</th><th scope="col">Revenue</th></tr></thead>
          <tbody>
            <tr *ngFor="let row of stats.revenueByCategory" data-testid="category-row">
              <td>{{ row.category }}</td>
              <td>{{ row.revenueCents | money }}</td>
            </tr>
          </tbody>
        </table>
      </ng-container>
    </ng-container>

    <p><button type="button" (click)="signOut()">Sign out</button></p>
  `,
})
export class DashboardComponent {
  readonly user$ = this.auth.user$;
  readonly stats$: Observable<LoadState<DashboardStats>>;

  constructor(private readonly auth: AuthService, private readonly router: Router, orders: OrderService) {
    this.stats$ = toLoadState(orders.getOrders().pipe(map(computeStats)));
  }

  /** Clears the session and goes back to the sign-in page. */
  signOut(): void {
    this.auth.logout();
    this.router.navigateByUrl('/login');
  }
}
