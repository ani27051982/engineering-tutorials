/**
 * Unit tests for catalog.service.
 *
 * @author Animesh Kumar Dubey
 */
import { BadRequestException } from '@nestjs/common';
import { Repository } from 'typeorm';
import { CatalogService } from '../../src/catalog/catalog.service';
import { ProductEntity } from '../../src/catalog/product.entity';
import { demoData } from '../support/app';

/** CatalogService with the repository mocked: no database at all. */
describe('CatalogService (unit)', () => {
  const { products } = demoData();
  let repo: jest.Mocked<Pick<Repository<ProductEntity>, 'find' | 'findOneBy' | 'count' | 'insert'>>;
  let service: CatalogService;

  beforeEach(() => {
    repo = {
      // A fresh copy each call: filterProducts sorts in place.
      find: jest.fn(async () => products.map((p) => ({ ...p }))),
      findOneBy: jest.fn(async ({ id }: any) => products.find((p) => p.id === id) ?? null),
      count: jest.fn(async () => 0),
      insert: jest.fn(async () => ({}) as any),
    } as any;
    service = new CatalogService(repo as unknown as Repository<ProductEntity>);
  });

  it('defaults to every product sorted by name', async () => {
    const names = (await service.list()).map((p) => p.name);
    expect(names).toHaveLength(12);
    expect(names[0]).toBe('Building Blocks Set');
  });

  it('searches, filters by category and sorts by price', async () => {
    const result = await service.list({ search: ' SET ', category: 'kitchen', sort: 'price-desc' });
    expect(result.map((p) => p.id)).toEqual([9]);
    const cheapFirst = await service.list({ category: 'toys', sort: 'price-asc' });
    expect(cheapFirst.map((p) => p.priceCents)).toEqual([1499, 1999, 4999]);
  });

  it('turns an unknown sort into a 400 with the shared message', async () => {
    await expect(service.list({ sort: 'rating' })).rejects.toThrow(new BadRequestException('Unknown sort rating'));
  });

  it('returns null for an unknown id and the product for a known one', async () => {
    expect(await service.findOne(999)).toBeNull();
    expect((await service.findOne(4))?.name).toBe('Mechanical Keyboard');
  });

  it('answers null for an id no integer column can hold, without asking the database', async () => {
    // PostgreSQL and SQL Server fail such a query instead of finding nothing.
    expect(await service.findOne(2_147_483_648)).toBeNull();
    expect(await service.findOne(1e20)).toBeNull();
    expect(repo.findOneBy).not.toHaveBeenCalled();
  });

  it('lists distinct categories A to Z', async () => {
    expect(await service.categories()).toEqual(['books', 'electronics', 'kitchen', 'toys']);
  });

  it('seeds the table only when it is empty', async () => {
    await service.onModuleInit();
    expect(repo.insert).toHaveBeenCalledTimes(1);
    repo.count.mockResolvedValueOnce(12);
    await service.onModuleInit();
    expect(repo.insert).toHaveBeenCalledTimes(1);
  });
});
