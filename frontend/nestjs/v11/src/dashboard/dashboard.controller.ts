/**
 * NestJS controller for the signed-in dashboard, serving cached stats and
 * orders filtered by status and a ParseDatePipe start date.
 *
 * @author Animesh Kumar Dubey
 */
import { CacheInterceptor, CacheTTL } from '@nestjs/cache-manager';
import { Controller, Get, ParseDatePipe, Query, UseInterceptors } from '@nestjs/common';
import { DashboardStats, Order } from '../logic/dashboard';
import { DashboardService } from './dashboard.service';
import { OrdersQueryDto } from './dto/orders-query.dto';

/** How long a computed dashboard may be served from the cache (milliseconds, as in every cache-manager since v5). */
export const DASHBOARD_TTL_MS = 5_000;

/** `/api/dashboard` and `/api/orders`, both for signed-in users only. */
@Controller()
export class DashboardController {
  constructor(private readonly dashboard: DashboardService) {}

  /**
   * `GET /api/dashboard`. `CacheInterceptor` stores the response under the
   * URL for a few seconds; in Nest 11 the store behind it is a Keyv instance
   * (cache-manager v6+), configured once in AppModule.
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

  /**
   * `GET /api/orders?status=paid&from=2026-11-10`.
   *
   * `ParseDatePipe` turns `from` into a `Date` (or answers 400 for
   * "not-a-date"); `optional: true` lets the parameter be left out.
   */
  @Get('orders')
  list(
    @Query() query: OrdersQueryDto,
    @Query('from', new ParseDatePipe({ optional: true })) from?: Date,
  ): Promise<Order[]> {
    return this.dashboard.list({ status: query.status, from });
  }
}
