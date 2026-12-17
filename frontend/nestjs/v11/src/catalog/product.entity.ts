/**
 * TypeORM entity for the product table, implementing the shared Product
 * interface with integer price and rating columns.
 *
 * @author Animesh Kumar Dubey
 */
import { Column, Entity, PrimaryColumn } from 'typeorm';
import { Product } from '../logic/catalog';

/**
 * The `product` table. It implements the shared `Product` interface, so a
 * row can be handed to `filterProducts` without any mapping.
 */
@Entity('product')
export class ProductEntity implements Product {
  /** Ids come from data/products.json, so they are not generated. */
  @PrimaryColumn('integer')
  id: number;

  @Column('varchar')
  name: string;

  @Column('varchar')
  category: string;

  /** Money is integer cents everywhere, never a float. */
  @Column('integer')
  priceCents: number;

  @Column('integer')
  stock: number;

  /** Rating times ten (47 = 4.7). */
  @Column('integer')
  rating: number;
}
