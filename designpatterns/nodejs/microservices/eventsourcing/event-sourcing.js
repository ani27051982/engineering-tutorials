/**
 * Event Sourcing: store what happened, derive the current state.
 *
 * A bank account is never saved as `{ balance: 3800 }`. Only its events are
 * saved, in an append-only {@link EventStore} with one stream per account:
 * `AccountOpened`, `MoneyDeposited`, `MoneyWithdrawn`, `AccountClosed`. The
 * balance is whatever replaying those events gives ({@link BankAccount.replay}).
 *
 * Every append says which stream version the writer based its decision on. If
 * someone else appended in the meantime, the versions differ and the append
 * fails ({@link ConcurrencyConflictError}): optimistic concurrency without
 * locks. The loser reloads, decides again and retries.
 *
 * This is the compact pattern lesson; `system-design/event-sourcing-cqrs` in
 * this repository goes further (snapshots, projections, schema changes).
 *
 * @module microservices/eventsourcing/event-sourcing
 *
 * @author Animesh Kumar Dubey
 */

/** An append's expected version did not match the stream's current version. */
export class ConcurrencyConflictError extends Error {
  /** @param {string} streamId @param {number} expected @param {number} actual */
  constructor(streamId, expected, actual) {
    super(`stream ${streamId}: expected version ${expected}, actual ${actual}`);
    this.name = 'ConcurrencyConflictError';
    this.streamId = streamId;
    this.expected = expected;
    this.actual = actual;
  }
}

/** A command broke a business rule (unknown or closed account, overdraft, ...). */
export class AccountError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'AccountError';
  }
}

/** The account exists from now on. */
export class AccountOpened {
  /** @param {string} owner */
  constructor(owner) {
    this.owner = owner;
    Object.freeze(this);
  }
}

/** Money came in. */
export class MoneyDeposited {
  /** @param {number} amountCents */
  constructor(amountCents) {
    this.amountCents = amountCents;
    Object.freeze(this);
  }
}

/** Money went out. */
export class MoneyWithdrawn {
  /** @param {number} amountCents */
  constructor(amountCents) {
    this.amountCents = amountCents;
    Object.freeze(this);
  }
}

/** No more commands are accepted. */
export class AccountClosed {
  constructor() {
    Object.freeze(this);
  }
}

/** An event as stored: which stream, its version there and its global position. */
export class RecordedEvent {
  /** @param {string} streamId @param {number} version @param {number} position @param {object} event */
  constructor(streamId, version, position, event) {
    Object.assign(this, { streamId, version, position, event });
    Object.freeze(this);
  }

  /** @returns {string} the event's class name, e.g. "MoneyDeposited" */
  get type() {
    return this.event.constructor.name;
  }
}

/** Append-only storage for event streams with per-stream versions. */
export class EventStore {
  /** @type {Map<string, RecordedEvent[]>} */
  #streams = new Map();
  /** @type {RecordedEvent[]} every event in append order (global positions) */
  #all = [];

  /**
   * @param {string} streamId
   * @returns {number} number of events in the stream; 0 if it does not exist
   */
  version(streamId) {
    return this.#streams.get(streamId)?.length ?? 0;
  }

  /**
   * Appends `events` if the stream is still at `expectedVersion`. All events
   * are written or none: the check happens before anything is added.
   * @param {string} streamId
   * @param {number} expectedVersion the version the caller read
   * @param {object[]} events
   * @returns {number} the new version
   * @throws {RangeError} if `events` is empty
   * @throws {ConcurrencyConflictError} if the stream moved on since the caller read it
   */
  append(streamId, expectedVersion, events) {
    if (events.length === 0) throw new RangeError('nothing to append');
    const actual = this.version(streamId);
    if (actual !== expectedVersion) throw new ConcurrencyConflictError(streamId, expectedVersion, actual);
    if (!this.#streams.has(streamId)) this.#streams.set(streamId, []);
    const stream = this.#streams.get(streamId);
    for (const event of events) {
      const recorded = new RecordedEvent(streamId, stream.length + 1, this.#all.length + 1, event);
      stream.push(recorded);
      this.#all.push(recorded);
    }
    return stream.length;
  }

  /**
   * @param {string} streamId
   * @returns {RecordedEvent[]} the stream's events, oldest first (empty for an unknown stream)
   */
  readStream(streamId) {
    return [...(this.#streams.get(streamId) ?? [])];
  }

  /**
   * Events of every stream with a global position greater than `afterPosition`:
   * what a projection or a relay subscribes to.
   * @param {number} [afterPosition=0]
   * @returns {RecordedEvent[]}
   */
  readAll(afterPosition = 0) {
    return this.#all.slice(Math.max(afterPosition, 0));
  }
}

/** Current state of an account, derived from its events. Never stored. */
export class BankAccount {
  /**
   * @param {string} accountId @param {string} owner @param {number} balanceCents
   * @param {boolean} isOpen @param {number} version
   */
  constructor(accountId, owner = '', balanceCents = 0, isOpen = false, version = 0) {
    Object.assign(this, { accountId, owner, balanceCents, isOpen, version });
    Object.freeze(this);
  }

  /**
   * Rebuilds the state by applying `recorded` in order.
   * @param {string} accountId
   * @param {RecordedEvent[]} recorded
   * @returns {BankAccount}
   */
  static replay(accountId, recorded) {
    let account = new BankAccount(accountId);
    for (const r of recorded) account = account.#apply(r.event, r.version);
    return account;
  }

  #apply(event, version) {
    // Applying an event never validates: the event already happened.
    const { accountId, owner, balanceCents, isOpen } = this;
    if (event instanceof AccountOpened) return new BankAccount(accountId, event.owner, 0, true, version);
    if (event instanceof MoneyDeposited) return new BankAccount(accountId, owner, balanceCents + event.amountCents, isOpen, version);
    if (event instanceof MoneyWithdrawn) return new BankAccount(accountId, owner, balanceCents - event.amountCents, isOpen, version);
    if (event instanceof AccountClosed) return new BankAccount(accountId, owner, balanceCents, false, version);
    throw new TypeError(`unknown event ${event}`);
  }

  // Decisions: check the rules against the current state and return the
  // events that should happen. They change nothing; the service appends.

  /**
   * @param {number} amountCents
   * @returns {object[]} the events of a deposit
   * @throws {AccountError} if the account is unknown or closed, or the amount is not positive
   */
  deposit(amountCents) {
    this.#requireOpen();
    requirePositive(amountCents);
    return [new MoneyDeposited(amountCents)];
  }

  /**
   * Withdrawing the whole balance is allowed; more is not (no overdraft).
   * @param {number} amountCents
   * @returns {object[]} the events of a withdrawal
   * @throws {AccountError} if the account is unknown or closed, or the amount is not positive or too large
   */
  withdraw(amountCents) {
    this.#requireOpen();
    requirePositive(amountCents);
    if (amountCents > this.balanceCents) {
      throw new AccountError(`insufficient funds: balance ${this.balanceCents}, requested ${amountCents}`);
    }
    return [new MoneyWithdrawn(amountCents)];
  }

  /**
   * @returns {object[]} the events of closing the account
   * @throws {AccountError} if the account is unknown or closed, or the balance is not zero
   */
  close() {
    this.#requireOpen();
    if (this.balanceCents !== 0) throw new AccountError('withdraw the balance before closing');
    return [new AccountClosed()];
  }

  #requireOpen() {
    if (this.version === 0) throw new AccountError(`unknown account ${this.accountId}`);
    if (!this.isOpen) throw new AccountError(`account ${this.accountId} is closed`);
  }
}

function requirePositive(amountCents) {
  if (amountCents <= 0) throw new AccountError('amount must be positive');
}

/** Load, decide, append: the application service around {@link BankAccount}. */
export class AccountService {
  #store;

  /** @param {EventStore} store one stream per account id */
  constructor(store) {
    this.#store = store;
  }

  /**
   * Replays the account's stream (an unknown account has version 0).
   * @param {string} accountId
   * @returns {BankAccount}
   */
  load(accountId) {
    return BankAccount.replay(accountId, this.#store.readStream(accountId));
  }

  /**
   * Starts a new stream.
   * @param {string} accountId @param {string} owner
   * @returns {number} the new version (1)
   * @throws {AccountError} if the stream already has events (open or closed)
   */
  openAccount(accountId, owner) {
    if (this.#store.version(accountId) !== 0) throw new AccountError(`account ${accountId} already exists`);
    return this.#store.append(accountId, 0, [new AccountOpened(owner)]);
  }

  /**
   * @param {string} accountId @param {number} amountCents
   * @returns {number} the new version
   * @throws {AccountError | ConcurrencyConflictError}
   */
  deposit(accountId, amountCents) {
    const account = this.load(accountId);
    return this.#store.append(accountId, account.version, account.deposit(amountCents));
  }

  /**
   * @param {string} accountId @param {number} amountCents
   * @returns {number} the new version
   * @throws {AccountError | ConcurrencyConflictError}
   */
  withdraw(accountId, amountCents) {
    const account = this.load(accountId);
    // Append with the version we decided on: if another writer got in first,
    // the balance we checked may be stale, so the append must fail.
    return this.#store.append(accountId, account.version, account.withdraw(amountCents));
  }

  /**
   * @param {string} accountId
   * @returns {number} the new version
   * @throws {AccountError | ConcurrencyConflictError}
   */
  closeAccount(accountId) {
    const account = this.load(accountId);
    return this.#store.append(accountId, account.version, account.close());
  }

  /**
   * @param {string} accountId
   * @returns {number} the balance after replaying every event
   * @throws {AccountError} if the account does not exist
   */
  balance(accountId) {
    const account = this.load(accountId);
    if (account.version === 0) throw new AccountError(`unknown account ${accountId}`);
    return account.balanceCents;
  }

  /**
   * @param {string} accountId
   * @returns {string[]} event type names, oldest first ([] if unknown)
   */
  history(accountId) {
    return this.#store.readStream(accountId).map((r) => r.type);
  }
}
