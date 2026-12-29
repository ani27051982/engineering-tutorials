/**
 * NestJS catalogue service that seeds products and searches, filters and sorts
 * them with the shared logic for REST and GraphQL.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable, OnModuleInit } from '@nestjs/common';
import { InjectRepository } from '@nestjs/typeorm';
import { Repository } from 'typeorm';
import { readDataFile } from '../common/data-file';
import { isPossibleId } from '../common/integer-id';
import { asBadRequest } from '../common/logic-errors';
import { CatalogQuery, Product, SortKey, categories, filterProducts } from '../logic/catalog';
import { ProductEntity } from './product.entity';

/** Loose query as it arrives from REST or GraphQL; missing fields get defaults. */
export interface ProductSearch {
  search?: string;
  category?: string;
  sort?: string;
}

/**
 * The catalogue's business logic, shared by the REST controller and the
 * GraphQL resolver. Neither of them touches the repository directly.
 */
@Injectable()
export class CatalogService implements OnModuleInit {
  constructor(@InjectRepository(ProductEntity) private readonly products: Repository<ProductEntity>) {}

  /**
   * Seeds the table once, when it is empty (every start on sql.js, the first
   * start on a real database). TypeORM has already created the table
   * (synchronize) by the time any provider receives a repository.
   */
  async onModuleInit(): Promise<void> {
    if ((await this.products.count()) === 0) {
      await this.products.insert(readDataFile<Product[]>('products'));
    }
  }

  /**
   * Search, filter and sort with the shared `filterProducts`.
   *
   * We load the whole (tiny) table and filter in memory so the rules are the
   * very same code the frontends run. With thousands of rows you would push
   * the filter into SQL instead and keep the shared function for tests.
   *
   * @throws BadRequestException for an unknown sort key.
   */
  async list(search: ProductSearch = {}): Promise<Product[]> {
    const query: CatalogQuery = {
      search: search.search ?? '',
      category: search.category ?? 'all',
      // filterProducts validates the key, so the cast is safe.
      sort: (search.sort ?? 'name') as SortKey,
    };
    const all = await this.products.find();
    return asBadRequest(() => filterProducts(all, query));
  }

  /** The product with this id, or `null`: callers decide between 404 and GraphQL `null`. */
  async findOne(id: number): Promise<Product | null> {
    return isPossibleId(id) ? this.products.findOneBy({ id }) : null;
  }

  /** Distinct categories, A to Z. */
  async categories(): Promise<string[]> {
    return categories(await this.products.find());
  }
}
