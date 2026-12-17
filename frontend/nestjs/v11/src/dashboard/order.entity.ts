/**
 * TypeORM entity for the orders table, implementing the shared Order interface
 * with status and ISO date columns.
 *
 * @author Animesh Kumar Dubey
 */
import { Column, Entity, PrimaryColumn } from 'typeorm';
import { Order, OrderStatus } from '../logic/dashboard';

/** The `orders` table (`order` alone is an SQL keyword). Seeded from data/orders.json. */
@Entity('orders')
export class OrderEntity implements Order {
  @PrimaryColumn('integer')
  id: number;

  @Column('varchar')
  customer: string;

  @Column('varchar')
  category: string;

  @Column('integer')
  totalCents: number;

  @Column('varchar')
  status: OrderStatus;

  /** ISO date `YYYY-MM-DD`; as text, it sorts chronologically. */
  @Column('varchar')
  createdAt: string;
}
