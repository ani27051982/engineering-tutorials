/**
 * Code-first GraphQL object type for Product, with integer fields declared
 * explicitly.
 *
 * @author Animesh Kumar Dubey
 */
import { Field, Int, ObjectType } from '@nestjs/graphql';
import { Product } from '../logic/catalog';

/**
 * The GraphQL `Product` type, code first: the class *is* the schema.
 *
 * Numbers need an explicit `() => Int`; TypeScript's `number` alone would
 * become GraphQL's `Float`.
 */
@ObjectType('Product')
export class ProductModel implements Product {
  @Field(() => Int)
  id: number;

  @Field()
  name: string;

  @Field()
  category: string;

  @Field(() => Int)
  priceCents: number;

  @Field(() => Int)
  stock: number;

  @Field(() => Int)
  rating: number;
}
