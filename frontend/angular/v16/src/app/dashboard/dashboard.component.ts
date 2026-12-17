/**
 * Standalone dashboard page that greets the user, derives order statistics with
 * toSignal, shows a category revenue table and offers sign-out.
 *
 * @author Animesh Kumar Dubey
 */
import { NgIf } from '@angular/common';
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
 */
@Component({
  selector: 'app-dashboard',
  standalone: true,
  imports: [NgIf, MoneyPipe, CategoryTableComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Dashboard</h1>
    <p data-testid="welcome">Welcome, {{ auth.user()?.name }}</p>
    <button type="button" (click)="signOut()">Sign out</button>

    <p *ngIf="state().loading">Loading orders…</p>
    <p *ngIf="state().error" role="alert">Could not load orders</p>
    <ng-container *ngIf="state().data as stats">
      <dl class="stats">
        <div><dt>Revenue</dt><dd data-testid="stat-revenue">{{ stats.revenueCents | money }}</dd></div>
        <div><dt>Paid orders</dt><dd data-testid="stat-orders">{{ stats.paidCount }}</dd></div>
        <div><dt>Average order</dt><dd data-testid="stat-average">{{ stats.averageOrderCents | money }}</dd></div>
        <div><dt>Top category</dt><dd data-testid="stat-top-category">{{ stats.topCategory ?? 'None' }}</dd></div>
      </dl>
      <app-category-table [rows]="stats.revenueByCategory" />
    </ng-container>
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
