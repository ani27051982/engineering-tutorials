/**
 * TypeORM entity for the orders table, implementing the shared Order interface
 * with status and ISO date columns that map the same way on every database.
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

  @Column({ type: String, length: 100 })
  customer: string;

  @Column({ type: String, length: 50 })
  category: string;

  @Column('integer')
  totalCents: number;

  @Column({ type: String, length: 20 })
  status: OrderStatus;

  /**
   * ISO date `YYYY-MM-DD`; as text, it sorts chronologically. Kept as text on
   * purpose: a DATE column comes back as a string from some drivers and as a
   * JS Date (midnight in some time zone) from others, and Oracle's DATE also
   * holds a time. Text is the same everywhere and matches the JSON contract.
   */
  @Column({ type: String, length: 10 })
  createdAt: string;
}
