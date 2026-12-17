/**
 * Backend for Frontend (BFF) pattern: one backend per kind of client.
 *
 * A phone and a desktop browser want different things from the same product
 * data. The mobile app wants few fields, small pages, thumbnails and a "next
 * page" pointer for infinite scroll; the website wants every field, bigger
 * numbered pages and related items in the same response. A single
 * general-purpose API ({@link CatalogService}) fits neither: mobile
 * over-fetches (description, full-size image, `stock`, `weightGrams`), and
 * web under-fetches (one extra call per product for related items). Each BFF
 * calls the general service and shapes its output for exactly one client;
 * domain logic stays in the domain service.
 *
 * Behaviour matches `fixtures/regression/backendforfrontend.json`.
 *
 * @module microservices/backendforfrontend/backend-for-frontend
 *
 * @author Animesh Kumar Dubey
 */

/** No product has this id. */
export class UnknownProductError extends Error {
  /** @param {string} id */
  constructor(id) {
    super(`unknown product ${id}`);
    this.name = 'UnknownProductError';
    this.statusCode = 404;
  }
}

/** Pages are 1-based; a page below 1 is a client bug, not an empty page. */
export class InvalidPageError extends RangeError {
  /** @param {number} page */
  constructor(page) {
    super(`pages start at 1, got ${page}`);
    this.name = 'InvalidPageError';
    this.statusCode = 400;
  }
}

/**
 * @typedef {object} Product the domain model
 * @property {string} id
 * @property {string} name
 * @property {string} description
 * @property {number} priceCents
 * @property {string} imageUrl full-size image
 * @property {string} category
 * @property {number} stock never sent to clients as-is
 * @property {number} weightGrams never sent to clients
 */

/** The general-purpose product domain service shared by every client. */
export class CatalogService {
  /** @type {Product[]} */
  #products;

  /** @param {Product[]} products the catalog, in the order lists and related items use */
  constructor(products) {
    this.#products = [...products];
  }

  /** @returns {number} number of products */
  count() {
    return this.#products.length;
  }

  /**
   * @param {number} offset first index
   * @param {number} limit maximum number of products
   * @returns {Product[]} empty past the end
   */
  listProducts(offset, limit) {
    return this.#products.slice(offset, offset + limit);
  }

  /**
   * @param {string} id
   * @returns {Product}
   * @throws {UnknownProductError}
   */
  getProduct(id) {
    const product = this.#products.find((p) => p.id === id);
    if (!product) throw new UnknownProductError(id);
    return product;
  }

  /**
   * Same category, catalog order, the product itself excluded.
   * @param {string} id
   * @param {number} limit
   * @returns {Product[]}
   * @throws {UnknownProductError}
   */
  relatedProducts(id, limit) {
    const product = this.getProduct(id);
    return this.#products.filter((p) => p.category === product.category && p.id !== id).slice(0, limit);
  }
}

/**
 * The 200-pixel rendition of an image (an image CDN resizes on the fly).
 * @param {string} imageUrl
 * @returns {string}
 */
export function thumbnailUrl(imageUrl) {
  return `${imageUrl}?w=200`;
}

/**
 * @param {number} pageSize
 */
function checkPageSize(pageSize) {
  if (!Number.isInteger(pageSize) || pageSize < 1) {
    throw new RangeError('pageSize must be a positive integer');
  }
}

/**
 * @param {number} page
 */
function checkPage(page) {
  if (!Number.isInteger(page) || page < 1) throw new InvalidPageError(page);
}

/** Backend for the mobile app: lean payloads, small pages. */
export class MobileBff {
  #catalog;
  #pageSize;

  /**
   * @param {CatalogService} catalog the domain service
   * @param {{pageSize?: number}} [options] phones show few rows: default 2
   */
  constructor(catalog, { pageSize = 2 } = {}) {
    checkPageSize(pageSize);
    this.#catalog = catalog;
    this.#pageSize = pageSize;
  }

  /**
   * One page of product cards for infinite scroll. A page past the end is empty.
   * @param {number} page 1-based
   * @returns {{items: Array<{id: string, name: string, priceCents: number, thumbnailUrl: string}>, nextPage: number | null}}
   * @throws {InvalidPageError} when page < 1
   */
  productList(page) {
    checkPage(page);
    const offset = (page - 1) * this.#pageSize;
    const items = this.#catalog.listProducts(offset, this.#pageSize).map((p) => ({
      id: p.id,
      name: p.name,
      priceCents: p.priceCents,
      thumbnailUrl: thumbnailUrl(p.imageUrl),
    }));
    // Compare with the catalog size, not "this page is full": a full last page has no next page.
    const more = offset + this.#pageSize < this.#catalog.count();
    return { items, nextPage: more ? page + 1 : null };
  }

  /**
   * The product screen. `inStock` is derived; the stock count stays private.
   * @param {string} id
   * @returns {{id: string, name: string, priceCents: number, thumbnailUrl: string, inStock: boolean}}
   * @throws {UnknownProductError}
   */
  productDetail(id) {
    const p = this.#catalog.getProduct(id);
    return { id: p.id, name: p.name, priceCents: p.priceCents, thumbnailUrl: thumbnailUrl(p.imageUrl), inStock: p.stock > 0 };
  }
}

/**
 * @param {Product} p
 * @returns {{id: string, name: string, description: string, priceCents: number, imageUrl: string, category: string, inStock: boolean}}
 */
function webView(p) {
  return {
    id: p.id,
    name: p.name,
    description: p.description,
    priceCents: p.priceCents,
    imageUrl: p.imageUrl,
    category: p.category,
    inStock: p.stock > 0,
  };
}

/** Backend for the website: full details, bigger pages, related items. */
export class WebBff {
  #catalog;
  #pageSize;
  #relatedLimit;

  /**
   * @param {CatalogService} catalog the domain service
   * @param {{pageSize?: number, relatedLimit?: number}} [options] defaults 4 and 3
   */
  constructor(catalog, { pageSize = 4, relatedLimit = 3 } = {}) {
    checkPageSize(pageSize);
    if (!Number.isInteger(relatedLimit) || relatedLimit < 0) {
      throw new RangeError('relatedLimit must be a non-negative integer');
    }
    this.#catalog = catalog;
    this.#pageSize = pageSize;
    this.#relatedLimit = relatedLimit;
  }

  /**
   * One numbered page. A page past the end is empty.
   * @param {number} page 1-based
   * @returns {{items: object[], page: number, pageSize: number, totalItems: number, totalPages: number}}
   * @throws {InvalidPageError} when page < 1
   */
  productList(page) {
    checkPage(page);
    const totalItems = this.#catalog.count();
    return {
      items: this.#catalog.listProducts((page - 1) * this.#pageSize, this.#pageSize).map(webView),
      page,
      pageSize: this.#pageSize,
      totalItems,
      totalPages: Math.ceil(totalItems / this.#pageSize),
    };
  }

  /**
   * The product page with related items aggregated server-side: the browser
   * makes one request instead of one per related product.
   * @param {string} id
   * @returns {object} the web view fields plus `related: [{id, name, priceCents}]`
   * @throws {UnknownProductError}
   */
  productDetail(id) {
    const view = webView(this.#catalog.getProduct(id));
    const related = this.#catalog
      .relatedProducts(id, this.#relatedLimit)
      .map((r) => ({ id: r.id, name: r.name, priceCents: r.priceCents }));
    return { ...view, related };
  }
}

/**
 * Runnable demo: one `CatalogService` is served through two backends, each
 * shaped for its client. The mobile BFF returns small pages with thumbnails
 * and a `nextPage` cursor; the web BFF returns bigger pages with totals and
 * related products. Shows the last page, an out-of-stock product, and the
 * errors for page 0 and an unknown product (each carries an HTTP status).
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/backendforfrontend/backend-for-frontend.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Backend for Frontend: mobile and web views of one catalog ==');
  const product = (id, name, category, priceCents, stock) => ({
    id,
    name,
    description: `${name}, described at length for the web`,
    priceCents,
    imageUrl: `https://img.example/${id}.jpg`,
    category,
    stock,
    weightGrams: 500,
  });
  const catalog = new CatalogService([
    product('p1', 'Trail Shoe', 'shoes', 8999, 12),
    product('p2', 'Road Shoe', 'shoes', 7999, 0),
    product('p3', 'Rain Jacket', 'jackets', 12_999, 3),
    product('p4', 'Track Shoe', 'shoes', 6999, 5),
    product('p5', 'Wool Cap', 'hats', 1999, 40),
  ]);
  const mobile = new MobileBff(catalog);
  const web = new WebBff(catalog);
  // Mobile: two items per page, only the fields a phone screen shows.
  const page1 = mobile.productList(1);
  console.log(`mobile productList(1) -> ${JSON.stringify(page1)}`);
  console.log(`mobile productList(3) (last page) -> nextPage ${mobile.productList(3).nextPage}, items ${mobile.productList(3).items.length}`);
  console.log(`mobile productDetail('p2') -> ${JSON.stringify(mobile.productDetail('p2'))}`);
  // Web: a bigger page plus totals for a numbered pager.
  const webPage = web.productList(1);
  console.log(`web productList(1) -> ${webPage.items.map((p) => p.id).join(', ')} (page ${webPage.page}/${webPage.totalPages}, ${webPage.totalItems} items)`);
  const detail = web.productDetail('p1');
  console.log(`web productDetail('p1') -> ${detail.name}, "${detail.description}", related ${JSON.stringify(detail.related)}`);
  try {
    mobile.productList(0);
  } catch (err) {
    console.log(`mobile productList(0) -> error: ${err.name}: ${err.message} (status ${err.statusCode})`);
  }
  try {
    web.productDetail('p9');
  } catch (err) {
    console.log(`web productDetail('p9') -> error: ${err.name}: ${err.message} (status ${err.statusCode})`);
  }
}

if (process.argv[1] === import.meta.filename) main();
