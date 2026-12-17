/**
 * Unit tests for catalog.controller.
 *
 * @author Animesh Kumar Dubey
 */
import { NotFoundException } from '@nestjs/common';
import { Test } from '@nestjs/testing';
import { CatalogController } from '../../src/catalog/catalog.controller';
import { CatalogService } from '../../src/catalog/catalog.service';

/** The controller with a mocked service, wired by Nest's testing module. */
describe('CatalogController (unit)', () => {
  const service = { list: jest.fn(), findOne: jest.fn(), categories: jest.fn() };
  let controller: CatalogController;

  beforeEach(async () => {
    jest.resetAllMocks();
    const moduleRef = await Test.createTestingModule({
      controllers: [CatalogController],
      providers: [{ provide: CatalogService, useValue: service }],
    }).compile();
    controller = moduleRef.get(CatalogController);
  });

  it('passes the query straight to the service', async () => {
    service.list.mockResolvedValue([]);
    await controller.list({ search: 'kite' });
    expect(service.list).toHaveBeenCalledWith({ search: 'kite' });
  });

  it('answers 404 when the service finds nothing', async () => {
    service.findOne.mockResolvedValue(null);
    await expect(controller.findOne(42)).rejects.toBeInstanceOf(NotFoundException);
  });

  it('returns the product when it exists', async () => {
    service.findOne.mockResolvedValue({ id: 1, name: 'Clean Code' });
    await expect(controller.findOne(1)).resolves.toMatchObject({ name: 'Clean Code' });
  });
});
