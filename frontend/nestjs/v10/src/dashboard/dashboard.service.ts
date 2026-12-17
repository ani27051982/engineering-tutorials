/**
 * NestJS dashboard service that seeds orders, computes stats with the shared
 * logic and lists orders newest first by status.
 *
 * @author Animesh Kumar Dubey
 */
import { BadRequestException, Injectable, OnModuleInit } from '@nestjs/common';
import { InjectRepository } from '@nestjs/typeorm';
import { Repository } from 'typeorm';
import { readDataFile } from '../common/data-file';
import { DashboardStats, Order, OrderStatus, computeStats } from '../logic/dashboard';
import { OrderEntity } from './order.entity';

/** The statuses an order can have, in the order the docs list them. */
export const ORDER_STATUSES: readonly OrderStatus[] = ['paid', 'refunded', 'pending'];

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
   * Orders newest first (id breaks ties on the same day), optionally only
   * one status.
   *
   * @throws BadRequestException for a status that is not paid/refunded/pending.
   */
  async list(status?: string): Promise<Order[]> {
    if (status !== undefined && !ORDER_STATUSES.includes(status as OrderStatus)) {
      throw new BadRequestException(`Unknown status ${status}`);
    }
    return this.orders.find({
      where: status ? { status: status as OrderStatus } : {},
      order: { createdAt: 'DESC', id: 'DESC' },
    });
  }
}
