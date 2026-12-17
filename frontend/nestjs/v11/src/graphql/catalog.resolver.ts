/**
 * Public GraphQL resolver for products, a single product and categories,
 * delegating to the same catalogue service as REST.
 *
 * @author Animesh Kumar Dubey
 */
import { Args, Int, Query, Resolver } from '@nestjs/graphql';
import { Public } from '../auth/public.decorator';
import { CatalogService } from '../catalog/catalog.service';
import { Product } from '../logic/catalog';
import { ProductModel } from './product.model';
import { ProductsArgs } from './products.args';

/**
 * GraphQL face of the catalogue. It holds no logic: it calls the very same
 * `CatalogService` as the REST controller, so both APIs always agree.
 * Public, like the REST catalogue (the global guard checks `@Public()` on
 * resolvers too).
 */
@Public()
@Resolver(() => ProductModel)
export class CatalogResolver {
  constructor(private readonly catalog: CatalogService) {}

  /** `products(search, category, sort): [Product!]!`; an unknown sort is a GraphQL error. */
  @Query(() => [ProductModel])
  products(@Args() args: ProductsArgs): Promise<Product[]> {
    return this.catalog.list(args);
  }

  /** `product(id: Int!): Product`: `null` for an unknown id (GraphQL's "not found"). */
  @Query(() => ProductModel, { nullable: true })
  product(@Args('id', { type: () => Int }) id: number): Promise<Product | null> {
    return this.catalog.findOne(id);
  }

  /** `categories: [String!]!` */
  @Query(() => [String])
  categories(): Promise<string[]> {
    return this.catalog.categories();
  }
}
