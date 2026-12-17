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

  it('asks for JSON', async () => {
    const spy = mockFetch();
    await getJson('/api/products.json');
    expect(spy.mock.calls[0][1]).toMatchObject({ headers: { accept: 'application/json' } });
  });
});
