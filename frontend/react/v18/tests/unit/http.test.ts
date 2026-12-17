/**
 * Unit tests for http.
 *
 * @author Animesh Kumar Dubey
 */
import { getJson, HttpError } from '../../src/app/http';
import { mockFetch } from '../helpers/mockFetch';

describe('getJson', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('parses the JSON body of a 200 response', async () => {
    mockFetch();
    const products = await getJson<{ id: number }[]>('/api/products.json');
    expect(products).toHaveLength(12);
  });

  it('throws an HttpError with the status for a non-2xx response', async () => {
    mockFetch({ failing: ['/api/orders.json'] });
    await expect(getJson('/api/orders.json')).rejects.toEqual(new HttpError(500, '/api/orders.json'));
  });

  it('passes the abort signal through to fetch', async () => {
    const spy = mockFetch();
    const controller = new AbortController();
    await getJson('/api/products.json', controller.signal);
    expect(spy.mock.calls[0][1]).toMatchObject({ signal: controller.signal });
  });
});
