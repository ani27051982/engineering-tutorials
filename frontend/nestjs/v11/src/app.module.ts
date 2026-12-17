/**
 * Root NestJS 11 module wiring global config, a Keyv-backed cache store, the
 * database and every lesson module.
 *
 * @author Animesh Kumar Dubey
 */
import { CacheModule } from '@nestjs/cache-manager';
import { Module } from '@nestjs/common';
import { ConfigModule } from '@nestjs/config';
import Keyv from 'keyv';
import { AuthModule } from './auth/auth.module';
import { CatalogModule } from './catalog/catalog.module';
import { DashboardModule } from './dashboard/dashboard.module';
import { DatabaseModule } from './database/database.module';
import { GraphqlApiModule } from './graphql/graphql-api.module';
import { HealthModule } from './health/health.module';
import { TodosModule } from './todos/todos.module';
import { WhatsNewModule } from './whats-new/whats-new.module';

/**
 * The root module: infrastructure first (config, cache, database), then one
 * module per lesson. Each lesson module is self-contained and can be read on
 * its own.
 */
@Module({
  imports: [
    // isGlobal: inject ConfigService anywhere without importing ConfigModule again.
    // Reads process.env and, if present, a .env file (see .env.example).
    ConfigModule.forRoot({ isGlobal: true, cache: true }),
    // Nest 11 uses cache-manager v6+, which stores through Keyv. `new Keyv()`
    // is an in-memory Map; swap in `new KeyvRedis(url)` (@keyv/redis) to share
    // the cache between instances. The TTL is in milliseconds.
    CacheModule.register({ isGlobal: true, ttl: 5_000, stores: [new Keyv()] }),
    DatabaseModule,
    AuthModule,
    HealthModule,
    CatalogModule,
    TodosModule,
    DashboardModule,
    GraphqlApiModule,
    WhatsNewModule,
  ],
})
export class AppModule {}
