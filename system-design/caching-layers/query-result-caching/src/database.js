/**
 * The database as the cache sees it: the table plus time and a limit.
 *
 * A read takes a connection (there are `slots`), runs on a snapshot, and its
 * answer needs `serviceMs` to come back. While it travels, writes go on
 * committing. That gap is where the store race of worked example 6 lives.
 * Reads that find no free connection wait in a FIFO queue. Writes commit at
 * once and do not use the read connections (a simplification of this lesson).
 * @module database
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown while the injected outage is on; the HTTP layer answers 503. */
export class DatabaseDown extends Error {
  constructor() {
    super('database unavailable');
  }
}

/** A read-limited front of a ProductTable. */
export class Database {
  /**
   * @param {object} o
   * @param {import('./table.js').ProductTable} o.table
   * @param {object} o.timers
   * @param {number} [o.slots=8] connections for reads
   * @param {number} [o.baseMs=4] time per read
   * @param {number} [o.perRowMs=0.01] extra time per index entry walked
   */
  constructor({ table, timers, slots = 8, baseMs = 4, perRowMs = 0.01 }) {
    Object.assign(this, { table, timers, slots, baseMs, perRowMs });
    this.waiting = [];
    this.inFlight = 0;
    /** Fault injection: while true every read fails. */
    this.down = false;
    this.stats = { queries: 0, examined: 0, errors: 0, peakInFlight: 0, peakQueue: 0 };
  }

  /**
   * @param {import('./query.js').Query} q
   * @returns {Promise<object>} the result of `ProductTable.run`
   */
  async query(q) {
    if (this.inFlight < this.slots) this.inFlight++;
    else {
      const turn = new Promise((resolve) => this.waiting.push(resolve));
      this.stats.peakQueue = Math.max(this.stats.peakQueue, this.waiting.length);
      await turn; // the finishing read hands over its connection, so inFlight stays the same
    }
    this.stats.peakInFlight = Math.max(this.stats.peakInFlight, this.inFlight);
    try {
      this.stats.queries++;
      if (this.down) {
        this.stats.errors++;
        throw new DatabaseDown();
      }
      const result = this.table.run(q); // the snapshot is taken here, the answer arrives later
      this.stats.examined += result.examined;
      await this.timers.sleep(this.baseMs + this.perRowMs * result.examined);
      return result;
    } finally {
      const next = this.waiting.shift();
      if (next) next();
      else this.inFlight--;
    }
  }
}
