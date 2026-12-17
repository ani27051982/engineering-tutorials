/**
 * Unit tests for catalog.resolver.
 *
 * @author Animesh Kumar Dubey
 */
import { CatalogService } from '../../src/catalog/catalog.service';
import { CatalogResolver } from '../../src/graphql/catalog.resolver';

/** The resolver is a thin shell: it must delegate every query to CatalogService. */
describe('CatalogResolver (unit)', () => {
  const catalog = {
    list: jest.fn().mockResolvedValue([{ id: 1 }]),
    findOne: jest.fn().mockResolvedValue(null),
    categories: jest.fn().mockResolvedValue(['books']),
  };
  const resolver = new CatalogResolver(catalog as unknown as CatalogService);

  it('products() passes the arguments on', async () => {
    await expect(resolver.products({ search: 'code', category: 'all', sort: 'name' })).resolves.toEqual([{ id: 1 }]);
    expect(catalog.list).toHaveBeenCalledWith({ search: 'code', category: 'all', sort: 'name' });
  });

  it('product() returns null for an unknown id instead of throwing', async () => {
    await expect(resolver.product(99)).resolves.toBeNull();
  });

  it('categories() delegates', async () => {
    await expect(resolver.categories()).resolves.toEqual(['books']);
  });
});
