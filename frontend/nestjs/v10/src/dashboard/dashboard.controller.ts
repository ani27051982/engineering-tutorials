/**
 * NestJS controller for the signed-in dashboard, serving cached aggregate stats
 * and an orders list filtered by status.
 *
 * @author Animesh Kumar Dubey
 */
import { CacheInterceptor, CacheTTL } from '@nestjs/cache-manager';
import { Controller, Get, Query, UseInterceptors } from '@nestjs/common';
import { DashboardStats, Order } from '../logic/dashboard';
import { DashboardService } from './dashboard.service';
import { OrdersQueryDto } from './dto/orders-query.dto';

/** How long a computed dashboard may be served from the cache (milliseconds in cache-manager 5). */
export const DASHBOARD_TTL_MS = 5_000;

/** `/api/dashboard` and `/api/orders`, both for signed-in users only. */
@Controller()
export class DashboardController {
  constructor(private readonly dashboard: DashboardService) {}

  /**
   * `GET /api/dashboard`. `CacheInterceptor` (from `@nestjs/cache-manager`
   * since Nest 10) stores the response under the URL for a few seconds, so a
   * dashboard that every user polls is computed once, not once per request.
   *
   * Safe here because the stats are the same for every user. Never cache a
   * per-user route (like /api/todos) by URL alone: user B would get user A's
   * data. The global guard still runs *before* the interceptor, so a cached
   * response is never served to a caller without a valid token.
   */
  @Get('dashboard')
  @UseInterceptors(CacheInterceptor)
  @CacheTTL(DASHBOARD_TTL_MS)
  stats(): Promise<DashboardStats> {
    return this.dashboard.stats();
  }

  /** `GET /api/orders?status=paid|refunded|pending` */
  @Get('orders')
  list(@Query() query: OrdersQueryDto): Promise<Order[]> {
    return this.dashboard.list(query.status);
  }
}
