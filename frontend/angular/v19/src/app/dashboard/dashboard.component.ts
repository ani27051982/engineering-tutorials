/**
 * Dashboard page that loads orders with rxResource, derives statistics in a
 * computed signal and defers the category revenue table.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { Router } from '@angular/router';

import { computeStats } from '../core/logic/dashboard';
import { AuthService } from '../auth/auth.service';
import { MoneyPipe } from '../shared/money.pipe';
import { CategoryTableComponent } from './category-table.component';
import { OrderService } from './order.service';

/**
 * The signed-in dashboard. The route's authGuard keeps signed-out users
 * away. The orders are an `rxResource()` (experimental in 19) and the stats
 * a `computed()` over its value; the category table is deferred.
 */
@Component({
  selector: 'app-dashboard',
  imports: [MoneyPipe, CategoryTableComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Dashboard</h1>
    <p data-testid="welcome">Welcome, {{ auth.user()?.name }}</p>
    <button type="button" (click)="signOut()">Sign out</button>

    @if (orders.error()) {
      <p role="alert">Could not load orders</p>
    } @else if (orders.hasValue()) {
      @let s = stats();
      <dl class="stats">
        <div><dt>Revenue</dt><dd data-testid="stat-revenue">{{ s.revenueCents | money }}</dd></div>
        <div><dt>Paid orders</dt><dd data-testid="stat-orders">{{ s.paidCount }}</dd></div>
        <div><dt>Average order</dt><dd data-testid="stat-average">{{ s.averageOrderCents | money }}</dd></div>
        <div><dt>Top category</dt><dd data-testid="stat-top-category">{{ s.topCategory ?? 'None' }}</dd></div>
      </dl>
      @defer (on idle) {
        <app-category-table [rows]="s.revenueByCategory" />
      } @placeholder {
        <p class="muted">The category table loads when the browser is idle.</p>
      } @loading {
        <p class="muted">Loading the category table…</p>
      }
    } @else {
      <p>Loading orders…</p>
    }
  `,
})
export class DashboardComponent {
  readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly orderService = inject(OrderService);

  /** The orders request as a resource: hasValue(), error(), value(), isLoading(). */
  readonly orders = rxResource({ loader: () => this.orderService.getOrders() });
  /** Statistics over the loaded orders (none yet → zeros). */
  readonly stats = computed(() => computeStats(this.orders.value() ?? []));

  /** Clears the session and goes to the sign-in page. */
  signOut(): void {
    this.auth.signOut();
    void this.router.navigateByUrl('/login');
  }
}
