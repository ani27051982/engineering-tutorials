/**
 * Public NestJS REST controller for the catalogue, exposing product search,
 * single product lookup and category listing.
 *
 * @author Animesh Kumar Dubey
 */
import { Controller, Get, NotFoundException, Param, ParseIntPipe, Query } from '@nestjs/common';
import { Public } from '../auth/public.decorator';
import { Product } from '../logic/catalog';
import { CatalogService } from './catalog.service';
import { ProductQueryDto } from './dto/product-query.dto';

/**
 * REST face of the catalogue. Public: browsing needs no sign-in.
 * The controller only translates HTTP to service calls and back.
 */
@Public()
@Controller()
export class CatalogController {
  constructor(private readonly catalog: CatalogService) {}

  /** `GET /api/products?search=&category=&sort=` */
  @Get('products')
  list(@Query() query: ProductQueryDto): Promise<Product[]> {
    return this.catalog.list(query);
  }

  /**
   * `GET /api/products/:id`. `ParseIntPipe` turns "7" into 7 and answers
   * 400 for "abc" before this method runs.
   */
  @Get('products/:id')
  async findOne(@Param('id', ParseIntPipe) id: number): Promise<Product> {
    const product = await this.catalog.findOne(id);
    if (!product) throw new NotFoundException(`No product with id ${id}`);
    return product;
  }

  /** `GET /api/categories` */
  @Get('categories')
  categories(): Promise<string[]> {
    return this.catalog.categories();
  }
}
