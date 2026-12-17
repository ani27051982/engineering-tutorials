/**
 * Query DTO for the product listing endpoint with optional search, category and
 * sort string fields.
 *
 * @author Animesh Kumar Dubey
 */
import { IsOptional, IsString } from 'class-validator';

/**
 * Query string of `GET /api/products`. Each field is optional; the service
 * fills in the contract's defaults (`''`, `'all'`, `'name'`).
 *
 * `@IsString()` rejects `?sort=a&sort=b`, which Express parses into an array.
 * Whether `sort` is a *known* key is the shared logic's job, not the DTO's,
 * so the 400 message is the same one the frontends show.
 */
export class ProductQueryDto {
  @IsOptional()
  @IsString()
  search?: string;

  @IsOptional()
  @IsString()
  category?: string;

  @IsOptional()
  @IsString()
  sort?: string;
}
