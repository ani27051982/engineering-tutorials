/**
 * GraphQL argument type for the products query, with defaulted search, category
 * and sort fields that pass the validation whitelist.
 *
 * @author Animesh Kumar Dubey
 */
import { ArgsType, Field } from '@nestjs/graphql';
import { IsOptional, IsString } from 'class-validator';

/**
 * Arguments of the `products` query:
 * `products(search: String = "", category: String = "all", sort: String = "name")`.
 *
 * The class-validator decorators are not decoration: the global
 * ValidationPipe runs with `whitelist: true` and would *strip* any field
 * without one, silently turning every search into an empty one.
 */
@ArgsType()
export class ProductsArgs {
  @Field(() => String, { nullable: true, defaultValue: '' })
  @IsOptional()
  @IsString()
  search?: string;

  @Field(() => String, { nullable: true, defaultValue: 'all' })
  @IsOptional()
  @IsString()
  category?: string;

  @Field(() => String, { nullable: true, defaultValue: 'name' })
  @IsOptional()
  @IsString()
  sort?: string;
}
