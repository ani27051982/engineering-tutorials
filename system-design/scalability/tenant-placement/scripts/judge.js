/**
 * The judge: writes down what clients were told, and looks into the databases afterwards. It knows nothing about
 * moves, maps or epochs, so it cannot make the mistake that it is looking for.
 * @module judge
 *
 * @author Animesh Kumar Dubey
 */

/** Remembers acknowledged and doubtful invoices. */
export class Judge {
  constructor() {
    this.told = new Map(); // tenant -> Map(name on the invoice -> {branch, cents, acknowledged})
  }

  /** An invoice was sent. Its `customer` is unique, so it can be found again. */
  sent(tenant, { customer, branch, cents }) {
    if (!this.told.has(tenant)) this.told.set(tenant, new Map());
    const mine = this.told.get(tenant);
    if (!mine.has(customer)) mine.set(customer, { branch, cents, acknowledged: false });
  }

  /** The client was told that it is there. */
  acknowledged(tenant, customer) {
    this.told.get(tenant).get(customer).acknowledged = true;
  }

  /** The customer has left, and with them all their invoices. */
  forget(tenant) {
    this.told.delete(tenant);
  }

  /** @returns {number} acknowledged invoices of all customers */
  get count() {
    let n = 0;
    for (const mine of this.told.values()) for (const i of mine.values()) if (i.acknowledged) n++;
    return n;
  }

  /**
   * Compares with the rows on the servers that serve each customer now.
   * @param {import('../src/platform.js').Platform} platform
   * @returns {{lost: number, doubled: number, wrong: number, foreign: number, owners: number}} `owners`: units that are not open in exactly one place
   */
  verdict(platform) {
    const v = { lost: 0, doubled: 0, wrong: 0, foreign: 0, owners: 0 };
    const { tenants, units } = platform.store.map;
    for (const [tenant, { units: mine }] of Object.entries(tenants)) {
      const rows = [];
      for (const unit of mine) {
        const open = [...platform.servers.values()].filter((s) => s.db.stateOf(unit) === 'open');
        if (open.length !== 1 || open[0].id !== units[unit].server) v.owners++;
        for (const s of open) rows.push(...s.db.invoices.get(unit).values());
      }
      const told = this.told.get(tenant) ?? new Map();
      const found = new Map();
      for (const row of rows) {
        const sent = told.get(row.customer);
        if (row.tenant !== tenant || !sent) v.foreign++;
        else if (sent.cents !== row.cents || sent.branch !== row.branch) v.wrong++;
        found.set(row.customer, (found.get(row.customer) ?? 0) + 1);
      }
      for (const n of found.values()) if (n > 1) v.doubled += n - 1;
      for (const [customer, i] of told) if (i.acknowledged && !found.has(customer)) v.lost++;
    }
    return v;
  }
}

/** Nothing is wrong. */
export const CLEAN = Object.freeze({ lost: 0, doubled: 0, wrong: 0, foreign: 0, owners: 0 });
