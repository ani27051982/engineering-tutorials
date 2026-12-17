/**
 * Consumer-driven contracts between the BFFs and the downstream services.
 *
 * A contract lists only the fields the BFFs actually READ from each
 * operation, with their types. Two uses:
 *
 * - In CI (tests/unit/contracts.test.js), every provider's real answers
 *   are checked against these contracts ("provider verification"), so a
 *   service team that renames `amountCents` learns it before deploying,
 *   not from a broken phone screen.
 * - At runtime the BFF checks each answer (cheap: a handful of fields), and
 *   a violation is a failed call (`contract` error, counted in
 *   bff_contract_violations_total) instead of a TypeError deep in the
 *   shaping code or, worse, `undefined` rendered on a screen.
 *
 * Extra fields are always allowed (tolerant reader): providers may add
 * fields freely, they may not remove or retype one a consumer reads.
 *
 * Schema language: 'string' | 'number' | 'boolean', a '?' suffix allows
 * null or a missing field, [schema] is an array of schema, {..} an object.
 * @module contracts
 *
 * @author Animesh Kumar Dubey
 */

const PRODUCT = { id: 'string', name: 'string', brand: 'string', category: 'string', status: 'string', description: 'string', images: ['string'], specs: { material: 'string', color: 'string' } };
const PRICE = { productId: 'string', currency: 'string', amountCents: 'number', listCents: 'number', version: 'number' };
const SUMMARY = { productId: 'string', average: 'number', count: 'number', histogram: ['number'], version: 'number' };
const REVIEW = { id: 'string', stars: 'number', text: 'string', author: 'string', createdAt: 'string' };
const RECS = { ids: ['string'], model: 'string' };

/** What the BFFs read, per `service.op`. */
export const CONTRACTS = Object.freeze({
  'catalog.list': { items: [PRODUCT], total: 'number' },
  'catalog.getMany': { items: [PRODUCT] },
  'pricing.getMany': { items: [PRICE] },
  'pricing.set': { price: PRICE },
  'reviews.summaries': { items: [SUMMARY] },
  'reviews.list': { items: [REVIEW], total: 'number', version: 'number' },
  'reviews.add': { review: REVIEW, version: 'number', duplicate: 'boolean' },
  'recommendations.forUser': RECS,
  'recommendations.similar': RECS,
});

function check(schema, value, path, out) {
  if (out.length >= 5) return; // enough to explain the break
  if (typeof schema === 'string') {
    const optional = schema.endsWith('?');
    const type = optional ? schema.slice(0, -1) : schema;
    if (value === undefined || value === null) {
      if (!optional) out.push(`${path} is missing`);
      return;
    }
    if (typeof value !== type || (type === 'number' && !Number.isFinite(value))) out.push(`${path} should be ${type}, got ${Array.isArray(value) ? 'array' : typeof value}`);
    return;
  }
  if (Array.isArray(schema)) {
    if (!Array.isArray(value)) {
      out.push(`${path} should be an array`);
      return;
    }
    value.forEach((v, i) => check(schema[0], v, `${path}[${i}]`, out));
    return;
  }
  if (value === null || typeof value !== 'object' || Array.isArray(value)) {
    out.push(`${path} should be an object`);
    return;
  }
  for (const [k, s] of Object.entries(schema)) check(s, value[k], path ? `${path}.${k}` : k, out);
}

/**
 * @param {string} name `service.op`
 * @param {unknown} body the decoded answer
 * @returns {string[]} violations (empty when the answer honours the contract)
 */
export function checkContract(name, body) {
  const schema = CONTRACTS[name];
  if (!schema) return [];
  const out = [];
  check(schema, body, '', out);
  return out;
}
