/**
 * Runnable example: plain TypeORM, outside Nest, against the database DB_TYPE
 * names. It writes the demo products and orders, reads them back with the
 * repository API and with SQL aggregates, shows a commit and a rollback, and
 * prints what each step returned.
 *
 * Run it (the database must be up, see databases/docker-compose.yml):
 *   make db-demo DB=postgres        # or mysql, oracle, mssql; no DB = sql.js in memory
 *   DB_TYPE=oracle npm run db:demo  # the same thing without make
 *
 * @author Animesh Kumar Dubey
 */
import { DataSource, In } from 'typeorm';
import { ProductEntity } from '../catalog/product.entity';
import { readDataFile } from '../common/data-file';
import { OrderEntity } from '../dashboard/order.entity';
import { Product } from '../logic/catalog';
import { Order, computeStats } from '../logic/dashboard';
import { TodoEntity } from '../todos/todo.entity';
import { EnvReader, databaseOptions, ensureNamespace, fromEnv, namespaceOf, resolveDbType } from './database-config';

/** Every entity of the app. Inside Nest, `autoLoadEntities` collects them instead. */
export const ENTITIES = [ProductEntity, OrderEntity, TodoEntity];

/** What the demo found, returned for the tests and printed for people. */
export interface DemoResult {
  type: string;
  productCount: number;
  cheapest: Product[];
  revenueByCategory: { category: string; revenueCents: number }[];
  /** `typeof` of a SUM() as the driver returned it, before Number(). */
  sumType: string;
  committedOrderFound: boolean;
  rolledBackOrderFound: boolean;
}

/** An order id far above the seed's 1001..1016, used only by this demo. */
const DEMO_ORDER_ID = 9001;

/** Thrown inside a transaction to roll it back on purpose. */
class Rollback extends Error {}

/**
 * Connects, writes, reads, prints, disconnects. Safe to run again and again:
 * it upserts the seed rows and deletes the one row it adds.
 */
export async function runDemo(read: EnvReader = fromEnv(), log: (line: string) => void = console.log): Promise<DemoResult> {
  const type = resolveDbType(read);
  await ensureNamespace(read);
  const ds = new DataSource({ ...databaseOptions(read), entities: ENTITIES });
  await ds.initialize();
  log(`Connected to ${type} (namespace ${type === 'sqljs' ? 'in memory' : namespaceOf(read)})`);

  try {
    const products = ds.getRepository(ProductEntity);
    const orders = ds.getRepository(OrderEntity);

    // 1. Write. save() selects by primary key, then INSERTs the new rows and
    //    UPDATEs the changed ones, so a second run changes nothing. It works on
    //    every database, unlike upsert(), which needs ON CONFLICT / ON
    //    DUPLICATE KEY support from the driver.
    await products.save(readDataFile<Product[]>('products'));
    await orders.save(readDataFile<Order[]>('orders'));
    const productCount = await products.count();
    log(`Saved ${productCount} products and ${await orders.count()} orders`);

    // 2. Read with the repository API. `take` becomes LIMIT on PostgreSQL,
    //    MySQL and SQLite, FETCH NEXT n ROWS ONLY on Oracle and OFFSET 0 ROWS
    //    FETCH NEXT n ROWS ONLY on SQL Server (which insists on an ORDER BY).
    const cheapest = await products.find({ order: { priceCents: 'ASC', id: 'ASC' }, take: 3 });
    log('Three cheapest products:');
    for (const p of cheapest) log(`  #${p.id} ${p.name} (${p.category}) ${(p.priceCents / 100).toFixed(2)}`);

    // 3. Read with SQL. TypeORM quotes the column names for each database
    //    ("totalCents", `totalCents`, [totalCents]). Order by the expression,
    //    not by its alias: Oracle upper-cases an unquoted alias and misses it.
    const raw: { category: string; revenue: unknown }[] = await orders
      .createQueryBuilder('o')
      .select('o.category', 'category')
      .addSelect('SUM(o.totalCents)', 'revenue')
      .where('o.status = :status', { status: 'paid' })
      .groupBy('o.category')
      .orderBy('SUM(o.totalCents)', 'DESC')
      .addOrderBy('o.category', 'ASC')
      .getRawMany();
    // SUM of an integer column is BIGINT on PostgreSQL and DECIMAL on MySQL;
    // node-postgres and mysql2 return both as strings so no digit is lost.
    // Oracle, SQL Server and SQLite hand back a JS number. Convert explicitly.
    const sumType = typeof raw[0]?.revenue;
    const revenueByCategory = raw.map((r) => ({ category: r.category, revenueCents: Number(r.revenue) }));
    log(`Paid revenue by category (SUM came back as ${sumType}):`);
    for (const r of revenueByCategory) log(`  ${r.category.padEnd(12)} ${(r.revenueCents / 100).toFixed(2)}`);
    const shared = computeStats(await orders.find()).revenueByCategory;
    log(`Same as the shared computeStats: ${JSON.stringify(shared) === JSON.stringify(revenueByCategory) ? 'yes' : 'NO'}`);

    // 4. A transaction that commits: insert, read back, then clean up. The
    //    first delete removes leftovers of a run that was interrupted.
    await orders.delete({ id: In([DEMO_ORDER_ID, DEMO_ORDER_ID + 1]) });
    await ds.transaction(async (em) => {
      await em.insert(OrderEntity, demoOrder(DEMO_ORDER_ID));
    });
    const committedOrderFound = (await orders.findOneBy({ id: DEMO_ORDER_ID })) !== null;
    log(`Committed order ${DEMO_ORDER_ID} is visible afterwards: ${committedOrderFound}`);
    await orders.delete({ id: DEMO_ORDER_ID });

    // 5. A transaction that fails: everything inside it is undone.
    try {
      await ds.transaction(async (em) => {
        await em.insert(OrderEntity, demoOrder(DEMO_ORDER_ID + 1));
        throw new Rollback('changed my mind');
      });
    } catch (err) {
      if (!(err instanceof Rollback)) throw err;
    }
    const rolledBackOrderFound = (await orders.findOneBy({ id: DEMO_ORDER_ID + 1 })) !== null;
    log(`Rolled-back order ${DEMO_ORDER_ID + 1} is visible afterwards: ${rolledBackOrderFound}`);

    return { type, productCount, cheapest, revenueByCategory, sumType, committedOrderFound, rolledBackOrderFound };
  } finally {
    // Close the pool, or Node keeps running until the server drops the sockets.
    await ds.destroy();
  }
}

function demoOrder(id: number): Order {
  return { id, customer: 'Demo Customer', category: 'books', totalCents: 1234, status: 'pending', createdAt: '2026-12-01' };
}

if (require.main === module) {
  runDemo().then(
    () => undefined,
    (err: unknown) => {
      console.error(err);
      process.exitCode = 1;
    },
  );
}
