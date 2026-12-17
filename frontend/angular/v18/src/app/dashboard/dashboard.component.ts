/**
 * Dashboard page showing order statistics named with @let and a category
 * revenue table deferred until the browser is idle.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { Router } from '@angular/router';
import { map } from 'rxjs';

import { DashboardStats, computeStats } from '../core/logic/dashboard';
import { AuthService } from '../auth/auth.service';
import { LoadState, loadingState, toLoadState } from '../shared/load-state';
import { MoneyPipe } from '../shared/money.pipe';
import { CategoryTableComponent } from './category-table.component';
import { OrderService } from './order.service';

/**
 * The signed-in dashboard. The route's authGuard keeps signed-out users
 * away; the stats are computed once from the orders response.
 *
 * The category table sits in a deferrable view (Angular 17): its component
 * is compiled into a separate chunk that the browser fetches when it is
 * idle, while the placeholder holds its place.
 */
@Component({
  selector: 'app-dashboard',
  standalone: true,
  imports: [MoneyPipe, CategoryTableComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Dashboard</h1>
    <p data-testid="welcome">Welcome, {{ auth.user()?.name }}</p>
    <button type="button" (click)="signOut()">Sign out</button>

    @if (state().loading) {
      <p>Loading orders…</p>
    } @else if (state().error) {
      <p role="alert">Could not load orders</p>
    } @else {
      <!-- @let (18.1) names the stats once; the plain @if below narrows away null. v17 needed a nested "@if (...; as stats)". -->
      @let stats = state().data;
      @if (stats) {
        <dl class="stats">
          <div><dt>Revenue</dt><dd data-testid="stat-revenue">{{ stats.revenueCents | money }}</dd></div>
          <div><dt>Paid orders</dt><dd data-testid="stat-orders">{{ stats.paidCount }}</dd></div>
          <div><dt>Average order</dt><dd data-testid="stat-average">{{ stats.averageOrderCents | money }}</dd></div>
          <div><dt>Top category</dt><dd data-testid="stat-top-category">{{ stats.topCategory ?? 'None' }}</dd></div>
        </dl>
        @defer (on idle) {
          <app-category-table [rows]="stats.revenueByCategory" />
        } @placeholder {
          <p class="muted">The category table loads when the browser is idle.</p>
        } @loading {
          <p class="muted">Loading the category table…</p>
        }
      }
    }
  `,
})
export class DashboardComponent {
  readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  /** Orders → stats, as a signal (loading, error or data). */
  readonly state = toSignal(toLoadState(inject(OrderService).getOrders().pipe(map(computeStats))), {
    initialValue: loadingState<DashboardStats>() as LoadState<DashboardStats>,
  });

  /** Clears the session and goes to the sign-in page. */
  signOut(): void {
    this.auth.signOut();
    void this.router.navigateByUrl('/login');
  }
}
