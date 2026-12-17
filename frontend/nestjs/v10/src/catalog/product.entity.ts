/**
 * TypeORM entity for the product table, implementing the shared Product
 * interface with integer price and rating columns that map the same way on
 * SQLite, PostgreSQL, MySQL, Oracle and SQL Server.
 *
 * @author Animesh Kumar Dubey
 */
import { Column, Entity, PrimaryColumn } from 'typeorm';
import { Product } from '../logic/catalog';

/**
 * The `product` table. It implements the shared `Product` interface, so a
 * row can be handed to `filterProducts` without any mapping.
 *
 * Portable column types (see the "Databases" section of the README):
 * - `'integer'` is INTEGER on SQLite and PostgreSQL, INT on MySQL and SQL
 *   Server, NUMBER on Oracle. Every driver returns it as a JS number.
 * - `type: String` with a length is VARCHAR(n) on SQLite, PostgreSQL and
 *   MySQL, VARCHAR2(n) on Oracle and NVARCHAR(n) (Unicode) on SQL Server.
 *   Always give a length: MySQL and SQL Server need one, and TypeORM would
 *   otherwise pick 255 there but "unlimited" on PostgreSQL.
 */
@Entity('product')
export class ProductEntity implements Product {
  /** Ids come from data/products.json, so they are not generated. */
  @PrimaryColumn('integer')
  id: number;

  @Column({ type: String, length: 100 })
  name: string;

  @Column({ type: String, length: 50 })
  category: string;

  /**
   * Money is integer cents everywhere, never a float. It also dodges DECIMAL,
   * which node-postgres and mysql2 return as a string.
   */
  @Column('integer')
  priceCents: number;

  @Column('integer')
  stock: number;

  /** Rating times ten (47 = 4.7). */
  @Column('integer')
  rating: number;
}
