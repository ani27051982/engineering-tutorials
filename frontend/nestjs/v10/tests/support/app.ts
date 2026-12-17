/**
 * Test helpers shared by the integration, regression and e2e suites.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import { JwtService } from '@nestjs/jwt';
import { Test, TestingModuleBuilder } from '@nestjs/testing';
import { readFileSync } from 'fs';
import { resolve } from 'path';
import { AppModule } from '../../src/app.module';
import { configureApp } from '../../src/common/configure-app';
import { Product } from '../../src/logic/catalog';
import { Order } from '../../src/logic/dashboard';

/** The account every frontend lesson signs in with. */
export const DEMO = { email: 'demo@example.com', password: 'Passw0rd!', name: 'Demo User' };

/**
 * The whole AppModule with a fresh in-memory database, configured like
 * main.ts, initialised (seeded) but not listening. supertest starts its own
 * ephemeral HTTP server from `app.getHttpServer()` when the e2e suite asks.
 *
 * @param customise optional hook to override providers or modules first.
 */
export async function createApp(customise?: (builder: TestingModuleBuilder) => TestingModuleBuilder): Promise<INestApplication> {
  let builder = Test.createTestingModule({ imports: [AppModule] });
  if (customise) builder = customise(builder);
  const moduleRef = await builder.compile();
  const app = configureApp(moduleRef.createNestApplication());
  await app.init();
  return app;
}

/**
 * A valid token for any email, signed with the app's own JwtService: how the
 * tests get a second user, since only the demo account can log in.
 */
export function tokenFor(app: INestApplication, email: string, name = 'Test User'): Promise<string> {
  return app.get(JwtService).signAsync({ sub: email, name });
}

/** The generated demo data, read the same way the app seeds it. */
export function demoData(): { products: Product[]; orders: Order[] } {
  const read = (name: string) => JSON.parse(readFileSync(resolve(process.cwd(), 'data', `${name}.json`), 'utf8'));
  return { products: read('products'), orders: read('orders') };
}
