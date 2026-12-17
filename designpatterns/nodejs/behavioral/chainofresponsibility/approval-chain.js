/**
 * Chain of Responsibility: an expense claim walks a chain of approvers.
 *
 * - `Approver` is the handler: it approves a claim or passes it to its
 *   successor. It knows its own successor and nothing else of the chain.
 * - `TeamLead`, `Manager` and `Director` are concrete handlers that differ
 *   only in name and limit.
 * - The client calls `approve(amountCents)` on the head of the chain.
 *
 * Behaviour matches `fixtures/regression/chainofresponsibility.json`.
 *
 * @module behavioral/chainofresponsibility/approval-chain
 *
 * @author Animesh Kumar Dubey
 */

/** `ApprovalResult.approvedBy` when nobody in the chain could approve. */
export const REJECTED = 'rejected';

/** Thrown for a negative expense amount. */
export class InvalidAmountError extends RangeError {
  /** @param {number} amountCents the rejected amount */
  constructor(amountCents) {
    super(`amount must not be negative: ${amountCents}`);
    this.name = 'InvalidAmountError';
  }
}

/**
 * Outcome of one claim.
 * @typedef {object} ApprovalResult
 * @property {string} approvedBy handler name, or `REJECTED`
 * @property {string[]} path every handler that looked at the claim, in order
 */

/**
 * Base handler. Subclasses pass their name and limit to the constructor.
 * A handler approves amounts up to and including its limit.
 */
export class Approver {
  /** @type {Approver | null} */
  #next = null;

  /**
   * @param {string} name shown in results
   * @param {number} limitCents highest amount this handler may approve
   */
  constructor(name, limitCents) {
    this.name = name;
    this.limitCents = limitCents;
  }

  /**
   * Links a successor and returns it, so `a.setNext(b).setNext(c)` builds a → b → c.
   * @param {Approver} handler
   * @returns {Approver} the successor
   */
  setNext(handler) {
    this.#next = handler;
    return handler;
  }

  /** @returns {Approver | null} the successor, or null at the end of the chain */
  nextHandler() {
    return this.#next;
  }

  /**
   * Whether this handler may approve the amount (limit inclusive). Override
   * to change one handler's rule without touching the others.
   * @param {number} amountCents
   * @returns {boolean}
   */
  canApprove(amountCents) {
    return amountCents <= this.limitCents;
  }

  /**
   * Starts the walk at this handler.
   * @param {number} amountCents integer cents, not negative
   * @returns {ApprovalResult}
   * @throws {InvalidAmountError} for a negative amount (checked once, here)
   */
  approve(amountCents) {
    if (!Number.isInteger(amountCents) || amountCents < 0) {
      throw new InvalidAmountError(amountCents);
    }
    return this.#handle(amountCents, []);
  }

  /**
   * One step of the walk. Each handler records itself before deciding, so a
   * rejected claim still shows everyone who looked at it.
   * @param {number} amountCents
   * @param {string[]} path
   * @returns {ApprovalResult}
   */
  #handle(amountCents, path) {
    path.push(this.name);
    if (this.canApprove(amountCents)) {
      return { approvedBy: this.name, path };
    }
    if (this.#next === null) {
      return { approvedBy: REJECTED, path };
    }
    return this.#next.#handle(amountCents, path);
  }
}

/** Approves claims up to 1,000.00 (100000 cents). */
export class TeamLead extends Approver {
  constructor() {
    super('TeamLead', 100_000);
  }
}

/** Approves claims up to 5,000.00 (500000 cents). */
export class Manager extends Approver {
  constructor() {
    super('Manager', 500_000);
  }
}

/** Approves claims up to 20,000.00 (2000000 cents). */
export class Director extends Approver {
  constructor() {
    super('Director', 2_000_000);
  }
}

/**
 * Builds TeamLead → Manager → Director.
 * @returns {Approver} the head of the chain
 */
export function defaultChain() {
  const head = new TeamLead();
  head.setNext(new Manager()).setNext(new Director());
  return head;
}
