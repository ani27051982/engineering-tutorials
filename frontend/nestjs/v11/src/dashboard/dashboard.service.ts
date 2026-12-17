/**
 * NestJS dashboard service that seeds orders, computes stats and lists orders
 * newest first, filtered by status and start date.
 *
 * @author Animesh Kumar Dubey
 */
import { BadRequestException, Injectable, OnModuleInit } from '@nestjs/common';
import { InjectRepository } from '@nestjs/typeorm';
import { FindOptionsWhere, MoreThanOrEqual, Repository } from 'typeorm';
import { readDataFile } from '../common/data-file';
import { DashboardStats, Order, OrderStatus, computeStats } from '../logic/dashboard';
import { OrderEntity } from './order.entity';

/** The statuses an order can have, in the order the docs list them. */
export const ORDER_STATUSES: readonly OrderStatus[] = ['paid', 'refunded', 'pending'];

/** Optional filters of `GET /api/orders`. */
export interface OrderFilter {
  status?: string;
  /** Only orders created on or after this day (compared as a UTC date). */
  from?: Date;
}

/** Dashboard figures over the `orders` table. */
@Injectable()
export class DashboardService implements OnModuleInit {
  constructor(@InjectRepository(OrderEntity) private readonly orders: Repository<OrderEntity>) {}

  /** Seeds the table from data/orders.json on first start. */
  async onModuleInit(): Promise<void> {
    if ((await this.orders.count()) === 0) {
      await this.orders.insert(readDataFile<Order[]>('orders'));
    }
  }

  /** `computeStats` over every order: only paid orders count as revenue. */
  async stats(): Promise<DashboardStats> {
    return computeStats(await this.orders.find());
  }

  /**
   * Orders newest first (id breaks ties on the same day), optionally one
   * status and/or only from a given day on.
   *
   * @throws BadRequestException for a status that is not paid/refunded/pending.
   */
  async list(filter: OrderFilter = {}): Promise<Order[]> {
    const { status, from } = filter;
    if (status !== undefined && !ORDER_STATUSES.includes(status as OrderStatus)) {
      throw new BadRequestException(`Unknown status ${status}`);
    }
    const where: FindOptionsWhere<OrderEntity> = {};
    if (status) where.status = status as OrderStatus;
    // createdAt is stored as "YYYY-MM-DD" text, which compares like a date.
    if (from) where.createdAt = MoreThanOrEqual(from.toISOString().slice(0, 10));
    return this.orders.find({ where, order: { createdAt: 'DESC', id: 'DESC' } });
  }
}
