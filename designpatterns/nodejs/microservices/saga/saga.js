/**
 * Saga pattern (orchestrated): a business transaction that spans several
 * services, where each step has a *compensating* action.
 *
 * Distributed services cannot share one database transaction. Instead, the
 * orchestrator runs steps in order; if one fails, it runs the compensations
 * of the steps that already succeeded, newest first. The result is
 * "semantically rolled back" (stock put back, card refunded) rather than
 * literally rolled back.
 *
 * Log format (matches `fixtures/regression/saga.json`):
 * "do:x" for a successful step, "fail:x" for the failing step and "undo:x"
 * for each compensation. The failing step itself is not compensated: it did
 * not complete, so each step's action must leave nothing behind when it throws.
 *
 * @module microservices/saga/saga
 *
 * @author Animesh Kumar Dubey
 */

/** Final saga statuses. */
export const SagaStatus = Object.freeze({
  COMPLETED: 'COMPLETED',
  COMPENSATED: 'COMPENSATED',
  /** A compensation itself failed: a human (or a retry job) must look at it. */
  COMPENSATION_FAILED: 'COMPENSATION_FAILED',
});

/**
 * @template C
 * @typedef {object} SagaStep
 * @property {string} name unique step name used in the log
 * @property {(context: C) => unknown | Promise<unknown>} action the forward step
 * @property {(context: C) => unknown | Promise<unknown>} compensate undoes `action`
 */

/**
 * @typedef {object} SagaResult
 * @property {string} status one of {@link SagaStatus}
 * @property {string[]} log ordered "do:", "fail:", "undo:" (and "undo-failed:") lines
 * @property {unknown} [error] the error that made the saga compensate
 */

/**
 * The orchestrator.
 * @template C
 */
export class Saga {
  /** @type {SagaStep<C>[]} */
  #steps;

  /** @param {SagaStep<C>[]} steps run in this order */
  constructor(steps) {
    const names = new Set();
    for (const step of steps) {
      if (typeof step.action !== 'function' || typeof step.compensate !== 'function') {
        throw new TypeError(`step ${step.name} needs action and compensate functions`);
      }
      if (names.has(step.name)) {
        throw new Error(`duplicate step name: ${step.name}`);
      }
      names.add(step.name);
    }
    this.#steps = [...steps];
  }

  /**
   * Runs the saga. Never throws for a step failure; the outcome is in the result.
   * @param {C} context shared object passed to every action and compensation
   * @returns {Promise<SagaResult>}
   */
  async run(context) {
    const log = [];
    /** @type {SagaStep<C>[]} */
    const completed = [];
    for (const step of this.#steps) {
      try {
        await step.action(context);
      } catch (error) {
        log.push(`fail:${step.name}`);
        const ok = await compensate(completed, context, log);
        return { status: ok ? SagaStatus.COMPENSATED : SagaStatus.COMPENSATION_FAILED, log, error };
      }
      log.push(`do:${step.name}`);
      completed.push(step);
    }
    return { status: SagaStatus.COMPLETED, log };
  }
}

/**
 * Runs compensations newest-first. A failing compensation is logged and the
 * rest still run: stopping would leave even more half-done work behind.
 * @template C
 * @param {SagaStep<C>[]} completed
 * @param {C} context
 * @param {string[]} log
 * @returns {Promise<boolean>} true if every compensation succeeded
 */
async function compensate(completed, context, log) {
  let allOk = true;
  for (const step of [...completed].reverse()) {
    try {
      await step.compensate(context);
      log.push(`undo:${step.name}`);
    } catch {
      log.push(`undo-failed:${step.name}`);
      allOk = false;
    }
  }
  return allOk;
}

/**
 * Runnable demo: an order saga with three local steps (reserve stock,
 * charge card, book courier), each paired with a compensation. The happy
 * path completes; a declined card undoes the stock reservation; a failed
 * courier booking undoes the payment and the stock in reverse order; and a
 * compensation that itself fails is reported as `COMPENSATION_FAILED`.
 * The services are small in-memory objects, so the effect of each undo is
 * printed.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/saga/saga.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
async function main() {
  console.log('== Saga: orchestrated steps with compensation ==');
  const stock = { A1: 5 };
  const payments = new Map();
  let refundWorks = true;
  const steps = [
    {
      name: 'reserve_stock',
      action: (c) => {
        if (stock[c.sku] < c.qty) throw new Error('out of stock');
        stock[c.sku] -= c.qty;
      },
      compensate: (c) => {
        stock[c.sku] += c.qty;
      },
    },
    {
      name: 'charge_card',
      action: (c) => {
        if (c.customer === 'declined') throw new Error('card declined');
        c.paymentId = `pay-${payments.size + 1}`;
        payments.set(c.paymentId, 'charged');
      },
      compensate: (c) => {
        if (!refundWorks) throw new Error('payment service down');
        payments.set(c.paymentId, 'refunded');
      },
    },
    {
      name: 'book_courier',
      action: (c) => {
        if (c.address === '') throw new Error('no address');
      },
      compensate: () => {},
    },
  ];
  const saga = new Saga(steps);
  const order = (customer, address = '1 Main St') => ({ sku: 'A1', qty: 2, customer, address });
  const show = async (label, ctx) => {
    const { status, log, error } = await saga.run(ctx);
    console.log(
      `${label} -> ${status} [${log.join(', ')}]${error ? ` (${error.message})` : ''}; stock A1 ${stock.A1}, payments ${JSON.stringify(Object.fromEntries(payments))}`,
    );
  };
  await show('happy path', order('c1'));
  await show('card declined', order('declined'));
  // Compensations run in reverse: refund the payment, then release the stock.
  await show('courier fails', order('c2', ''));
  refundWorks = false;
  // The failed undo is logged, the remaining undos still run, and the status says so.
  await show('courier fails, refund fails', order('c3', ''));
  try {
    new Saga([steps[0], steps[0]]);
  } catch (err) {
    console.log(`new Saga([reserve_stock, reserve_stock]) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
