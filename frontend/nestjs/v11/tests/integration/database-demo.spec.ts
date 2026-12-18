/**
 * Integration test for the runnable TypeORM demo (src/database/demo.ts) on
 * the default sql.js database in memory: it writes the seed, reads it back
 * with the repository API and with SQL aggregates, and shows that a committed
 * transaction is visible while a rolled-back one is not.
 *
 * @author Animesh Kumar Dubey
 */
import { fromEnv } from '../../src/database/database-config';
import { ENTITIES, runDemo } from '../../src/database/demo';
import { readDataFile } from '../../src/common/data-file';
import { Product } from '../../src/logic/catalog';
import { Order, computeStats } from '../../src/logic/dashboard';

describe('runDemo on sql.js (integration)', () => {
  it('writes the seed, aggregates it like computeStats and proves commit and rollback', async () => {
    const lines: string[] = [];
    const result = await runDemo(fromEnv({}), (line) => lines.push(line));

    const products = readDataFile<Product[]>('products');
    const orders = readDataFile<Order[]>('orders');
    expect(result.type).toBe('sqljs');
    expect(result.productCount).toBe(products.length);

    const cheapest = [...products].sort((a, b) => a.priceCents - b.priceCents || a.id - b.id).slice(0, 3);
    expect(result.cheapest.map((p) => p.id)).toEqual(cheapest.map((p) => p.id));

    expect(result.revenueByCategory).toEqual(computeStats(orders).revenueByCategory);
    expect(result.sumType).toBe('number');
    expect(result.committedOrderFound).toBe(true);
    expect(result.rolledBackOrderFound).toBe(false);

    expect(lines[0]).toBe('Connected to sqljs (namespace in memory)');
    expect(lines).toContain(`Saved ${products.length} products and ${orders.length} orders`);
    expect(lines).toContain('Same as the shared computeStats: yes');
    expect(lines).toContain('Committed order 9001 is visible afterwards: true');
    expect(lines).toContain('Rolled-back order 9002 is visible afterwards: false');
  });

  it('is safe to run twice: the second run finds the same rows', async () => {
    const quiet = () => undefined;
    const first = await runDemo(fromEnv({}), quiet);
    const second = await runDemo(fromEnv({}), quiet);
    expect(second).toEqual(first);
  });

  it('lists every entity of the app', () => {
    expect(ENTITIES.map((e) => e.name).sort()).toEqual(['OrderEntity', 'ProductEntity', 'TodoEntity']);
  });
});
