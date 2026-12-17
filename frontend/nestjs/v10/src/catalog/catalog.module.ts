/**
 * NestJS catalogue module registering the product entity, controller and
 * service, exporting the service for GraphQL reuse.
 *
 * @author Animesh Kumar Dubey
 */
import { Module } from '@nestjs/common';
import { TypeOrmModule } from '@nestjs/typeorm';
import { CatalogController } from './catalog.controller';
import { CatalogService } from './catalog.service';
import { ProductEntity } from './product.entity';

/**
 * The catalogue lesson. `forFeature` registers the entity (picked up by
 * `autoLoadEntities`) and makes `Repository<ProductEntity>` injectable here.
 * `CatalogService` is exported so the GraphQL module can reuse it.
 */
@Module({
  imports: [TypeOrmModule.forFeature([ProductEntity])],
  controllers: [CatalogController],
  providers: [CatalogService],
  exports: [CatalogService],
})
export class CatalogModule {}
