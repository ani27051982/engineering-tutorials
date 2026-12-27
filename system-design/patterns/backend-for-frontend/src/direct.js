/**
 * The other alternative: no BFF, the app calls every service itself (over
 * a thin pass-through edge). This is the device's code, written as well as
 * it can be: batch endpoints, independent calls in parallel. It still
 * pays for it:
 *
 * - one round trip per call over the radio, in dependent waves (the list
 *   before its prices, recommendations before their products);
 * - every byte every service returns, because the services do not know
 *   what this screen shows;
 * - no deadlines that know which part is optional, and nothing shared
 *   between users (no server-side coalescing or cache).
 *
 * Used by the load simulation and the worked examples; it has no HTTP
 * route because it runs on the phone.
 * @module direct
 *
 * @author Animesh Kumar Dubey
 */

/** What each client kind asks the services for. */
export const DIRECT = Object.freeze({
  mobile: { pageSize: 10, recs: 4, similar: 4, reviews: 1, ratingsOnRecs: false },
  web: { pageSize: 24, recs: 12, similar: 12, reviews: 5, ratingsOnRecs: true },
});

export class DirectClient {
  /**
   * @param {{transport: {request: Function}, kind: 'mobile'|'web'}} o the transport
   *   carries the device's own link (round trip time and bandwidth)
   */
  constructor({ transport, kind }) {
    this.transport = transport;
    this.kind = kind;
    this.config = DIRECT[kind];
  }

  /**
   * Runs one screen; returns what it rendered and what it cost. If it fails,
   * the error carries `cost`: the calls that went out were paid for all the
   * same, and the object keeps counting while the others are still running.
   */
  async #screen(fn) {
    const cost = { roundTrips: 0, bytes: 0 };
    const call = async (service, op, args) => {
      cost.roundTrips++;
      const r = await this.transport.request(service, op, args);
      cost.bytes += r.bytes;
      return r.body;
    };
    try {
      return { body: await fn(call), ...cost };
    } catch (err) {
      throw Object.assign(err, { cost });
    }
  }

  async #hydrate(call, ids, withRatings) {
    const [products, prices, summaries] = await Promise.all([
      call('catalog', 'getMany', { ids }),
      call('pricing', 'getMany', { ids }),
      withRatings ? call('reviews', 'summaries', { ids }) : null,
    ]);
    return { products: products.items, prices: prices.items, summaries: summaries?.items ?? [] };
  }

  /** The home screen: first page plus personal recommendations. */
  home({ userId, page = 1 }) {
    const c = this.config;
    return this.#screen(async (call) => {
      const [page1, recs] = await Promise.all([
        call('catalog', 'list', { offset: (page - 1) * c.pageSize, limit: c.pageSize }).then(async (list) => {
          const ids = list.items.map((p) => p.id);
          const [prices, summaries] = await Promise.all([call('pricing', 'getMany', { ids }), call('reviews', 'summaries', { ids })]);
          return { list, prices: prices.items, summaries: summaries.items };
        }),
        call('recommendations', 'forUser', { userId, limit: c.recs }).then((r) => this.#hydrate(call, r.ids, c.ratingsOnRecs)),
      ]);
      return { page: page1, recs };
    });
  }

  /** The product screen. */
  product({ id }) {
    const c = this.config;
    return this.#screen(async (call) => {
      const [product, price, summary, reviews, similar] = await Promise.all([
        call('catalog', 'getMany', { ids: [id] }),
        call('pricing', 'getMany', { ids: [id] }),
        call('reviews', 'summaries', { ids: [id] }),
        call('reviews', 'list', { productId: id, limit: c.reviews }),
        call('recommendations', 'similar', { productId: id, limit: c.similar }).then((r) => this.#hydrate(call, r.ids, c.ratingsOnRecs)),
      ]);
      return { product: product.items[0], price: price.items[0], summary: summary.items[0], reviews, similar };
    });
  }
}
