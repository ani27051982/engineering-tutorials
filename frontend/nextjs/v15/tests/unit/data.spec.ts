/**
 * @jest-environment node
 *
 * @author Animesh Kumar Dubey
 */
import { dataDir, loadOrders, loadProducts } from '@/server/data';

describe('server data', () => {
  afterEach(() => {
    delete process.env.TUTORIAL_DATA_DIR;
  });

  it('reads the products from data/products.json', async () => {
    const products = await loadProducts();
    expect(products).toHaveLength(12);
    expect(products[0]).toEqual(expect.objectContaining({ id: 1, name: 'Clean Code' }));
  });

  it('reads the orders from data/orders.json', async () => {
    expect(await loadOrders()).toHaveLength(16);
  });

  it('rejects when the data folder is missing', async () => {
    process.env.TUTORIAL_DATA_DIR = '/nonexistent/tutorial-data';
    expect(dataDir()).toBe('/nonexistent/tutorial-data');
    await expect(loadProducts()).rejects.toThrow(/ENOENT/);
  });
});
