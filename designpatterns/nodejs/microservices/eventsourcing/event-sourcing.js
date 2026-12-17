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

/**
 * Runnable demo: a bank account whose state is never stored, only its
 * events. Each command loads the account by replaying its stream, decides
 * which events should happen and appends them. Shows the history, rebuilding
 * an old state from a prefix of the stream, an optimistic-concurrency
 * conflict when a writer uses a stale version, and the business errors
 * (overdraft, closing with money left, using a closed account).
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/eventsourcing/event-sourcing.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Event Sourcing: a replayed bank account ==');
  const store = new EventStore();
  const accounts = new AccountService(store);
  console.log(`openAccount('a1', 'ann') -> version ${accounts.openAccount('a1', 'ann')}`);
  console.log(`deposit 5000 -> version ${accounts.deposit('a1', 5000)}`);
  console.log(`withdraw 1200 -> version ${accounts.withdraw('a1', 1200)}`);
  console.log(`balance('a1') -> ${accounts.balance('a1')} (replayed from ${store.version('a1')} events)`);
  console.log(`history('a1') -> [${accounts.history('a1').join(', ')}]`);
  // Any past state can be rebuilt by replaying only the first events.
  const asOfV2 = BankAccount.replay('a1', store.readStream('a1').slice(0, 2));
  console.log(`replay of the first 2 events -> balance ${asOfV2.balanceCents}, version ${asOfV2.version}`);
  try {
    // A second writer decided at version 1 but the stream is already at 3.
    store.append('a1', 1, [new MoneyDeposited(100)]);
  } catch (err) {
    console.log(`append('a1', expectedVersion 1) -> error: ${err.name}: ${err.message}`);
  }
  const attempts = [
    ['withdraw 9999', () => accounts.withdraw('a1', 9999)],
    ['closeAccount with 3800 left', () => accounts.closeAccount('a1')],
    ["deposit to unknown 'a2'", () => accounts.deposit('a2', 100)],
  ];
  for (const [label, attempt] of attempts) {
    try {
      attempt();
    } catch (err) {
      console.log(`${label} -> error: ${err.name}: ${err.message}`);
    }
  }
  accounts.withdraw('a1', 3800);
  console.log(`withdraw 3800, closeAccount -> version ${accounts.closeAccount('a1')}; isOpen ${accounts.load('a1').isOpen}`);
  try {
    accounts.deposit('a1', 10);
  } catch (err) {
    console.log(`deposit after close -> error: ${err.name}: ${err.message}`);
  }
  console.log(`readAll() -> ${store.readAll().map((r) => `#${r.position} ${r.streamId}v${r.version} ${r.type}`).join(', ')}`);
}

if (process.argv[1] === import.meta.filename) main();
