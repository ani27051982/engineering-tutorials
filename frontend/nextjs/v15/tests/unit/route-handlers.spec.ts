/**
 * @jest-environment node
 *
 * Route handlers are plain functions from Request to Response.
 *
 * @author Animesh Kumar Dubey
 */
import { GET } from '@/app/api/whats-new/time/route';
import { onRequestError } from '@/instrumentation';

describe('GET /api/whats-new/time', () => {
  it('answers with the current time on every call (GET handlers are not cached in 15)', async () => {
    jest.useFakeTimers().setSystemTime(new Date('2026-01-01T00:00:00Z'));
    const first = await GET().json();
    jest.setSystemTime(new Date('2026-01-01T00:00:05Z'));
    const second = await GET().json();
    jest.useRealTimers();
    expect(first).toEqual({ now: '2026-01-01T00:00:00.000Z' });
    expect(second).toEqual({ now: '2026-01-01T00:00:05.000Z' });
  });
});

describe('onRequestError', () => {
  it('logs the error with the request and the kind of route', async () => {
    const log = jest.spyOn(console, 'error').mockImplementation(() => undefined);
    await onRequestError(
      new Error('boom'),
      { path: '/catalog', method: 'GET', headers: {} },
      { routerKind: 'App Router', routePath: '/catalog', routeType: 'render', renderSource: 'react-server-components', revalidateReason: undefined },
    );
    expect(log).toHaveBeenCalledWith('[onRequestError] GET /catalog (render): boom');
    log.mockRestore();
  });
});
