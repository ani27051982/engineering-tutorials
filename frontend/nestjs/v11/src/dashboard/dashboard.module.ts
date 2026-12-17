/**
 * NestJS dashboard module registering the order entity, controller and service,
 * relying on the globally registered cache.
 *
 * @author Animesh Kumar Dubey
 */
import { Module } from '@nestjs/common';
import { TypeOrmModule } from '@nestjs/typeorm';
import { DashboardController } from './dashboard.controller';
import { DashboardService } from './dashboard.service';
import { OrderEntity } from './order.entity';

/**
 * The dashboard lesson. The cache store itself is registered once, globally,
 * in AppModule (`CacheModule.register({ isGlobal: true })`), so this module
 * only uses the interceptor.
 */
@Module({
  imports: [TypeOrmModule.forFeature([OrderEntity])],
  controllers: [DashboardController],
  providers: [DashboardService],
  exports: [DashboardService],
})
export class DashboardModule {}
