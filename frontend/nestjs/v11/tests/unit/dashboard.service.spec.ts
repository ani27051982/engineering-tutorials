/**
 * Unit tests for dashboard.service.
 *
 * @author Animesh Kumar Dubey
 */
import { BadRequestException } from '@nestjs/common';
import { MoreThanOrEqual, Repository } from 'typeorm';
import { DashboardService } from '../../src/dashboard/dashboard.service';
import { OrderEntity } from '../../src/dashboard/order.entity';
import { computeStats } from '../../src/logic/dashboard';
import { demoData } from '../support/app';

describe('DashboardService (unit)', () => {
  const { orders } = demoData();
  const repo = { find: jest.fn(), count: jest.fn(), insert: jest.fn() };
  const service = new DashboardService(repo as unknown as Repository<OrderEntity>);

  beforeEach(() => {
    jest.resetAllMocks();
    repo.find.mockResolvedValue(orders);
  });

  it('computes the stats with the shared computeStats', async () => {
    await expect(service.stats()).resolves.toEqual(computeStats(orders));
  });

  it('asks the database for newest first, optionally one status', async () => {
    await service.list();
    expect(repo.find).toHaveBeenLastCalledWith({ where: {}, order: { createdAt: 'DESC', id: 'DESC' } });
    await service.list({ status: 'refunded' });
    expect(repo.find).toHaveBeenLastCalledWith({ where: { status: 'refunded' }, order: { createdAt: 'DESC', id: 'DESC' } });
  });

  it('turns a from date into a createdAt >= YYYY-MM-DD condition', async () => {
    await service.list({ from: new Date('2026-11-20') });
    const where = repo.find.mock.calls[0][0].where;
    expect(where.createdAt).toEqual(MoreThanOrEqual('2026-11-20'));
  });

  it('rejects an unknown status before touching the database', async () => {
    await expect(service.list({ status: 'shipped' })).rejects.toThrow(new BadRequestException('Unknown status shipped'));
    expect(repo.find).not.toHaveBeenCalled();
  });
});
