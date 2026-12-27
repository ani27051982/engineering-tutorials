/**
 * The anti-corruption layer (ACL): the only code in the new world that
 * knows the legacy model. The monolith keeps orders in ORD_HDR with
 * one-letter status codes, money as decimal strings, order lines packed
 * into one text column, and local time without an offset; customers in
 * CUST_MST with split names and status codes. The new services never see
 * any of that: backfill, CDC and reverse sync call these functions, and the
 * new domain model stays clean.
 *
 *   legacy ORD_HDR '0001234'                  domain orders 'o-0001234'
 *   { ORD_NO: '0001234',                      { id: 'o-0001234',
 *     CUST_NO: '00042',                         customerId: 'c-00042',
 *     TENANT_CD: 'ACME',                        tenant: 'acme',
 *     ORD_STAT: 'H',                            status: 'on_hold',
 *     CURR_CD: 'USD',                           currency: 'USD',
 *     TOT_AMT: '44.97',                         totalCents: 4497,
 *     LINES: 'SKU-12*2@19.99;SKU-7*1@4.99',     lines: [{sku, qty, priceCents}],
 *     CRT_TS: '20261201093000' }                createdAt: '2026-12-01T15:30:00Z' }
 *
 * Translation is total in both directions for every known value and fails
 * loudly (AclError) for an unknown one, so a bad legacy row goes to the
 * CDC dead-letter list instead of being stored half translated.
 * @module acl
 *
 * @author Animesh Kumar Dubey
 */

/** The monolith writes local time of its data centre with no offset (fixed UTC-6). */
export const LEGACY_UTC_OFFSET_HOURS = -6;

export class AclError extends Error {
  constructor(message) {
    super(message);
    this.name = 'AclError';
  }
}

export const ORDER_STATUS = Object.freeze({ O: 'open', S: 'shipped', X: 'cancelled', H: 'on_hold' });
export const CUSTOMER_STATUS = Object.freeze({ A: 'active', I: 'inactive', S: 'suspended' });
const invert = (o) => Object.fromEntries(Object.entries(o).map(([k, v]) => [v, k]));
const ORDER_CODE = invert(ORDER_STATUS);
const CUSTOMER_CODE = invert(CUSTOMER_STATUS);

/**
 * Exact decimal string to cents: '19.99' -> 1999. No floating point.
 * @param {string} s
 * @returns {number}
 */
export function parseMoney(s) {
  const m = /^(\d{1,9})(?:\.(\d{1,2}))?$/.exec(String(s));
  if (!m) throw new AclError(`bad legacy amount ${JSON.stringify(s)}`);
  return Number(m[1]) * 100 + Number((m[2] ?? '0').padEnd(2, '0'));
}

/**
 * The first version of the ACL (kept to show the bug): parse as a float and
 * truncate. 19.99 * 100 is 1998.9999999999998 in binary floating point, so
 * it stores 1998. See bug_acl_float_parsing_loses_a_cent.
 * @param {string} s
 * @returns {number}
 */
export function parseMoneyFloat(s) {
  return Math.trunc(Number(s) * 100);
}

/** @param {number} cents @returns {string} '19.99' */
export function formatMoney(cents) {
  return `${Math.floor(cents / 100)}.${String(cents % 100).padStart(2, '0')}`;
}

/**
 * '20261201093000' in legacy local time -> '2026-12-01T15:30:00Z'.
 * @param {string} ts
 * @returns {string}
 */
export function parseLegacyTs(ts) {
  const m = /^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})$/.exec(String(ts));
  if (!m) throw new AclError(`bad legacy timestamp ${JSON.stringify(ts)}`);
  const [, y, mo, d, h, mi, s] = m.map(Number);
  const iso = new Date(Date.UTC(y, mo - 1, d, h - LEGACY_UTC_OFFSET_HOURS, mi, s)).toISOString().replace('.000Z', 'Z');
  // Date.UTC rolls 30 February over to 2 March: refuse a date that does not exist.
  if (formatLegacyTs(iso) !== m[0]) throw new AclError(`bad legacy timestamp ${JSON.stringify(ts)}`);
  return iso;
}

/** '2026-12-01T15:30:00Z' -> '20261201093000' (legacy local time). */
export function formatLegacyTs(iso) {
  const t = Date.parse(iso);
  if (Number.isNaN(t)) throw new AclError(`bad timestamp ${JSON.stringify(iso)}`);
  return new Date(t + LEGACY_UTC_OFFSET_HOURS * 3600_000).toISOString().slice(0, 19).replace(/[-T:]/g, '');
}

/**
 * 'SKU-12*2@19.99;SKU-7*1@4.99' -> [{sku, qty, priceCents}].
 * @param {string} text @param {(s: string) => number} [money]
 */
export function parseLines(text, money = parseMoney) {
  if (text === '') return [];
  return String(text).split(';').map((part) => {
    const m = /^([A-Z0-9-]{1,32})\*(\d{1,4})@([\d.]+)$/.exec(part);
    if (!m) throw new AclError(`bad legacy order line ${JSON.stringify(part)}`);
    return { sku: m[1], qty: Number(m[2]), priceCents: money(m[3]) };
  });
}

/** @param {{sku: string, qty: number, priceCents: number}[]} lines @returns {string} */
export function formatLines(lines) {
  return lines.map((l) => `${l.sku}*${l.qty}@${formatMoney(l.priceCents)}`).join(';');
}

export const orderIdOf = (ordNo) => `o-${ordNo}`;
export const customerIdOf = (custNo) => `c-${custNo}`;
export const ordNoOf = (id) => id.slice(2);
export const custNoOf = (id) => id.slice(2);

/** A text column that must have a value (NULL is a poison row, not a crash). */
function textOf(row, column) {
  if (typeof row[column] !== 'string') throw new AclError(`${column} is ${JSON.stringify(row[column])}, not text`);
  return row[column];
}

/**
 * @param {object} row an ORD_HDR row
 * @param {{money?: (s: string) => number}} [o] the money parser (the float bug is injectable)
 * @returns {object} domain order
 */
export function orderToDomain(row, { money = parseMoney } = {}) {
  const status = ORDER_STATUS[row.ORD_STAT];
  if (!status) throw new AclError(`unknown ORD_STAT ${JSON.stringify(row.ORD_STAT)} on order ${row.ORD_NO}`);
  if (!/^[A-Z]{3}$/.test(row.CURR_CD ?? '')) throw new AclError(`bad CURR_CD on order ${row.ORD_NO}`);
  return {
    id: orderIdOf(row.ORD_NO),
    customerId: customerIdOf(textOf(row, 'CUST_NO')),
    tenant: textOf(row, 'TENANT_CD').toLowerCase(),
    status,
    currency: row.CURR_CD,
    totalCents: money(row.TOT_AMT),
    lines: parseLines(row.LINES, money),
    createdAt: parseLegacyTs(row.CRT_TS),
  };
}

/** @param {object} order domain order @returns {object} ORD_HDR row */
export function orderToLegacy(order) {
  const code = ORDER_CODE[order.status];
  if (!code) throw new AclError(`no legacy code for status ${order.status}`);
  return {
    ORD_NO: ordNoOf(order.id),
    CUST_NO: custNoOf(order.customerId),
    TENANT_CD: order.tenant.toUpperCase(),
    ORD_STAT: code,
    CURR_CD: order.currency,
    TOT_AMT: formatMoney(order.totalCents),
    LINES: formatLines(order.lines),
    CRT_TS: formatLegacyTs(order.createdAt),
  };
}

/** @param {object} row a CUST_MST row @returns {object} domain customer */
export function customerToDomain(row) {
  const status = CUSTOMER_STATUS[row.STAT_CD];
  if (!status) throw new AclError(`unknown STAT_CD ${JSON.stringify(row.STAT_CD)} on customer ${row.CUST_NO}`);
  return {
    id: customerIdOf(row.CUST_NO),
    tenant: textOf(row, 'TENANT_CD').toLowerCase(),
    name: { first: textOf(row, 'NM_FIRST').trim(), last: textOf(row, 'NM_LAST').trim() },
    email: textOf(row, 'EMAIL_ADDR').trim().toLowerCase(),
    status,
    updatedAt: parseLegacyTs(row.UPD_TS),
  };
}

/** @param {object} c domain customer @returns {object} CUST_MST row */
export function customerToLegacy(c) {
  const code = CUSTOMER_CODE[c.status];
  if (!code) throw new AclError(`no legacy code for status ${c.status}`);
  return {
    CUST_NO: custNoOf(c.id),
    TENANT_CD: c.tenant.toUpperCase(),
    NM_FIRST: c.name.first,
    NM_LAST: c.name.last,
    EMAIL_ADDR: c.email,
    STAT_CD: code,
    UPD_TS: formatLegacyTs(c.updatedAt),
  };
}

/**
 * How each legacy table maps to a new store table, in both directions.
 * Backfill, CDC, checksums and reverse sync all go through this one table.
 * `money` lets a test or scenario plug in the buggy float parser.
 */
export function mappings({ money = parseMoney } = {}) {
  return {
    ORD_HDR: { target: 'orders', key: orderIdOf, toDomain: (row) => orderToDomain(row, { money }) },
    CUST_MST: { target: 'customers', key: customerIdOf, toDomain: customerToDomain },
    orders: { target: 'ORD_HDR', key: ordNoOf, toDomain: orderToLegacy },
    customers: { target: 'CUST_MST', key: custNoOf, toDomain: customerToLegacy },
  };
}
