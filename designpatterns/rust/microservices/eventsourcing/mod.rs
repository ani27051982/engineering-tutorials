//! # Event Sourcing
//!
//! A bank account whose state is never stored. Only its events are stored, in
//! an append-only [`EventStore`] with one stream per account:
//! `AccountOpened`, `MoneyDeposited`, `MoneyWithdrawn`, `AccountClosed`. The
//! balance is whatever replaying those events gives ([`BankAccount::replay`]).
//!
//! Every append says which stream version the writer based its decision on.
//! If someone else appended in the meantime the versions differ and the
//! append fails with [`EventStoreError::ConcurrencyConflict`]: optimistic
//! concurrency without locks. The loser reloads, decides again and retries.
//!
//! This is the compact pattern lesson; `system-design/event-sourcing-cqrs`
//! in this repository goes further (snapshots, projections, schema changes).
//!
//! ```
//! use designpatterns::microservices::eventsourcing::*;
//! let mut accounts = AccountService::new(EventStore::new());
//! accounts.open_account("a1", "ann").unwrap();
//! accounts.deposit("a1", 5_000).unwrap();
//! accounts.withdraw("a1", 1_200).unwrap();
//! assert_eq!(accounts.balance("a1"), Ok(3_800));
//! assert!(accounts.store_mut().append("a1", 1, vec![AccountEvent::MoneyDeposited { amount_cents: 1 }]).is_err());
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

/// Errors of the event store.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum EventStoreError {
    /// The append's expected version did not match the stream's version.
    ConcurrencyConflict {
        /// The stream.
        stream_id: String,
        /// The version the writer read.
        expected: u64,
        /// The stream's version now.
        actual: u64,
    },
    /// An append with no events.
    EmptyAppend,
}

impl fmt::Display for EventStoreError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            EventStoreError::ConcurrencyConflict {
                stream_id,
                expected,
                actual,
            } => {
                write!(
                    f,
                    "stream {stream_id}: expected version {expected}, actual {actual}"
                )
            }
            EventStoreError::EmptyAppend => f.write_str("nothing to append"),
        }
    }
}

impl std::error::Error for EventStoreError {}

/// An event as stored: its stream, its 1-based version in that stream and its
/// 1-based position across all streams.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RecordedEvent<E> {
    /// Which stream.
    pub stream_id: String,
    /// Version within the stream.
    pub version: u64,
    /// Global position.
    pub position: u64,
    /// The event itself.
    pub event: E,
}

/// Append-only storage for event streams with per-stream versions.
#[derive(Debug, Clone)]
pub struct EventStore<E> {
    streams: BTreeMap<String, Vec<RecordedEvent<E>>>,
    all: Vec<RecordedEvent<E>>, // every event in append order (global positions)
}

impl<E> Default for EventStore<E> {
    fn default() -> Self {
        EventStore {
            streams: BTreeMap::new(),
            all: Vec::new(),
        }
    }
}

impl<E: Clone> EventStore<E> {
    /// A store with no streams.
    pub fn new() -> Self {
        Self::default()
    }

    /// Number of events in the stream; 0 if it does not exist.
    pub fn version(&self, stream_id: &str) -> u64 {
        self.streams.get(stream_id).map_or(0, |s| s.len() as u64)
    }

    /// Appends `events` if the stream is still at `expected_version` and
    /// returns the new version. All events are written or none: the check
    /// happens before anything is added.
    ///
    /// # Errors
    /// [`EventStoreError::EmptyAppend`] or [`EventStoreError::ConcurrencyConflict`].
    pub fn append(
        &mut self,
        stream_id: &str,
        expected_version: u64,
        events: Vec<E>,
    ) -> Result<u64, EventStoreError> {
        if events.is_empty() {
            return Err(EventStoreError::EmptyAppend);
        }
        let actual = self.version(stream_id);
        if actual != expected_version {
            return Err(EventStoreError::ConcurrencyConflict {
                stream_id: stream_id.to_string(),
                expected: expected_version,
                actual,
            });
        }
        let stream = self.streams.entry(stream_id.to_string()).or_default();
        for event in events {
            let recorded = RecordedEvent {
                stream_id: stream_id.to_string(),
                version: stream.len() as u64 + 1,
                position: self.all.len() as u64 + 1,
                event,
            };
            stream.push(recorded.clone());
            self.all.push(recorded);
        }
        Ok(stream.len() as u64)
    }

    /// The stream's events, oldest first (empty for an unknown stream).
    pub fn read_stream(&self, stream_id: &str) -> &[RecordedEvent<E>] {
        self.streams.get(stream_id).map_or(&[], Vec::as_slice)
    }

    /// Events of every stream with a global position greater than
    /// `after_position`: what a projection or a relay subscribes to.
    pub fn read_all(&self, after_position: u64) -> &[RecordedEvent<E>] {
        let start = usize::try_from(after_position)
            .unwrap_or(usize::MAX)
            .min(self.all.len());
        &self.all[start..]
    }
}

/// The events of a bank account.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AccountEvent {
    /// The account exists from now on.
    AccountOpened {
        /// Account holder.
        owner: String,
    },
    /// Money came in.
    MoneyDeposited {
        /// Amount in cents.
        amount_cents: i64,
    },
    /// Money went out.
    MoneyWithdrawn {
        /// Amount in cents.
        amount_cents: i64,
    },
    /// No more commands are accepted.
    AccountClosed,
}

impl AccountEvent {
    /// The event's type name, e.g. `"MoneyDeposited"`.
    pub fn type_name(&self) -> &'static str {
        match self {
            AccountEvent::AccountOpened { .. } => "AccountOpened",
            AccountEvent::MoneyDeposited { .. } => "MoneyDeposited",
            AccountEvent::MoneyWithdrawn { .. } => "MoneyWithdrawn",
            AccountEvent::AccountClosed => "AccountClosed",
        }
    }
}

/// A command broke a business rule, or the append failed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AccountError {
    /// No `AccountOpened` in the stream.
    UnknownAccount(String),
    /// The account was closed.
    AccountClosed(String),
    /// Opening a stream that already has events.
    AccountExists(String),
    /// An amount <= 0.
    InvalidAmount(i64),
    /// A withdrawal larger than the balance (no overdraft).
    InsufficientFunds {
        /// Current balance.
        balance: i64,
        /// Amount asked for.
        requested: i64,
    },
    /// Closing with money still in the account.
    NonZeroBalance(i64),
    /// The append failed (another writer got in first).
    Store(EventStoreError),
}

impl fmt::Display for AccountError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            AccountError::UnknownAccount(id) => write!(f, "unknown account {id}"),
            AccountError::AccountClosed(id) => write!(f, "account {id} is closed"),
            AccountError::AccountExists(id) => write!(f, "account {id} already exists"),
            AccountError::InvalidAmount(a) => write!(f, "amount must be positive, got {a}"),
            AccountError::InsufficientFunds { balance, requested } => {
                write!(
                    f,
                    "insufficient funds: balance {balance}, requested {requested}"
                )
            }
            AccountError::NonZeroBalance(b) => {
                write!(f, "withdraw the balance ({b}) before closing")
            }
            AccountError::Store(e) => e.fmt(f),
        }
    }
}

impl std::error::Error for AccountError {}

impl From<EventStoreError> for AccountError {
    fn from(e: EventStoreError) -> Self {
        AccountError::Store(e)
    }
}

/// Current state of an account, derived from its events. Never stored.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct BankAccount {
    /// Account (= stream) id.
    pub account_id: String,
    /// Account holder.
    pub owner: String,
    /// Balance in cents.
    pub balance_cents: i64,
    /// False before opening and after closing.
    pub is_open: bool,
    /// Version of the last applied event; 0 means the account does not exist.
    pub version: u64,
}

impl BankAccount {
    /// Rebuilds the state by applying `recorded` in order. Applying never
    /// validates: a stored event already happened.
    pub fn replay(account_id: &str, recorded: &[RecordedEvent<AccountEvent>]) -> Self {
        let mut a = BankAccount {
            account_id: account_id.to_string(),
            ..Default::default()
        };
        for r in recorded {
            match &r.event {
                AccountEvent::AccountOpened { owner } => {
                    a.owner = owner.clone();
                    a.balance_cents = 0;
                    a.is_open = true;
                }
                AccountEvent::MoneyDeposited { amount_cents } => a.balance_cents += amount_cents,
                AccountEvent::MoneyWithdrawn { amount_cents } => a.balance_cents -= amount_cents,
                AccountEvent::AccountClosed => a.is_open = false,
            }
            a.version = r.version;
        }
        a
    }

    // The decisions below check the rules against the current state and
    // return the events that should happen. They change nothing.

    /// The events of a deposit.
    ///
    /// # Errors
    /// Unknown or closed account, or an amount <= 0.
    pub fn deposit(&self, amount_cents: i64) -> Result<Vec<AccountEvent>, AccountError> {
        self.require_open()?;
        require_positive(amount_cents)?;
        Ok(vec![AccountEvent::MoneyDeposited { amount_cents }])
    }

    /// The events of a withdrawal; withdrawing the whole balance is allowed.
    ///
    /// # Errors
    /// Unknown or closed account, an amount <= 0, or more than the balance.
    pub fn withdraw(&self, amount_cents: i64) -> Result<Vec<AccountEvent>, AccountError> {
        self.require_open()?;
        require_positive(amount_cents)?;
        if amount_cents > self.balance_cents {
            return Err(AccountError::InsufficientFunds {
                balance: self.balance_cents,
                requested: amount_cents,
            });
        }
        Ok(vec![AccountEvent::MoneyWithdrawn { amount_cents }])
    }

    /// The events of closing the account.
    ///
    /// # Errors
    /// Unknown or closed account, or a non-zero balance.
    pub fn close(&self) -> Result<Vec<AccountEvent>, AccountError> {
        self.require_open()?;
        if self.balance_cents != 0 {
            return Err(AccountError::NonZeroBalance(self.balance_cents));
        }
        Ok(vec![AccountEvent::AccountClosed])
    }

    fn require_open(&self) -> Result<(), AccountError> {
        if self.version == 0 {
            return Err(AccountError::UnknownAccount(self.account_id.clone()));
        }
        if !self.is_open {
            return Err(AccountError::AccountClosed(self.account_id.clone()));
        }
        Ok(())
    }
}

fn require_positive(amount_cents: i64) -> Result<(), AccountError> {
    if amount_cents <= 0 {
        return Err(AccountError::InvalidAmount(amount_cents));
    }
    Ok(())
}

/// Load, decide, append: the application service around [`BankAccount`].
/// It owns the store (one stream per account id).
#[derive(Debug, Default)]
pub struct AccountService {
    store: EventStore<AccountEvent>,
}

impl AccountService {
    /// A service that keeps accounts in `store`.
    pub fn new(store: EventStore<AccountEvent>) -> Self {
        AccountService { store }
    }

    /// The underlying store, for reads.
    pub fn store(&self) -> &EventStore<AccountEvent> {
        &self.store
    }

    /// The underlying store, for raw appends that bypass the business rules.
    pub fn store_mut(&mut self) -> &mut EventStore<AccountEvent> {
        &mut self.store
    }

    /// Replays the account's stream (an unknown account has version 0).
    pub fn load(&self, account_id: &str) -> BankAccount {
        BankAccount::replay(account_id, self.store.read_stream(account_id))
    }

    /// Starts a new stream and returns its version (1).
    ///
    /// # Errors
    /// [`AccountError::AccountExists`] if the stream has events (open or closed).
    pub fn open_account(&mut self, account_id: &str, owner: &str) -> Result<u64, AccountError> {
        if self.store.version(account_id) != 0 {
            return Err(AccountError::AccountExists(account_id.to_string()));
        }
        Ok(self.store.append(
            account_id,
            0,
            vec![AccountEvent::AccountOpened {
                owner: owner.to_string(),
            }],
        )?)
    }

    /// Deposits and returns the new version.
    ///
    /// # Errors
    /// See [`BankAccount::deposit`].
    pub fn deposit(&mut self, account_id: &str, amount_cents: i64) -> Result<u64, AccountError> {
        self.decide(account_id, |a| a.deposit(amount_cents))
    }

    /// Withdraws and returns the new version.
    ///
    /// # Errors
    /// See [`BankAccount::withdraw`].
    pub fn withdraw(&mut self, account_id: &str, amount_cents: i64) -> Result<u64, AccountError> {
        self.decide(account_id, |a| a.withdraw(amount_cents))
    }

    /// Closes the account and returns the new version.
    ///
    /// # Errors
    /// See [`BankAccount::close`].
    pub fn close_account(&mut self, account_id: &str) -> Result<u64, AccountError> {
        self.decide(account_id, BankAccount::close)
    }

    fn decide(
        &mut self,
        account_id: &str,
        decision: impl FnOnce(&BankAccount) -> Result<Vec<AccountEvent>, AccountError>,
    ) -> Result<u64, AccountError> {
        let account = self.load(account_id);
        let events = decision(&account)?;
        // Append with the version we decided on: if another writer got in
        // first, the state we checked may be stale, so the append must fail.
        Ok(self.store.append(account_id, account.version, events)?)
    }

    /// Balance after replaying every event.
    ///
    /// # Errors
    /// [`AccountError::UnknownAccount`].
    pub fn balance(&self, account_id: &str) -> Result<i64, AccountError> {
        let account = self.load(account_id);
        if account.version == 0 {
            return Err(AccountError::UnknownAccount(account_id.to_string()));
        }
        Ok(account.balance_cents)
    }

    /// Event type names of the stream, oldest first (empty if unknown).
    pub fn history(&self, account_id: &str) -> Vec<&'static str> {
        self.store
            .read_stream(account_id)
            .iter()
            .map(|r| r.event.type_name())
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn deposit(amount_cents: i64) -> AccountEvent {
        AccountEvent::MoneyDeposited { amount_cents }
    }

    #[test]
    fn store_versions_streams_and_numbers_positions_globally() {
        let mut s = EventStore::new();
        assert_eq!(s.version("a"), 0);
        assert_eq!(
            s.append(
                "a",
                0,
                vec![
                    AccountEvent::AccountOpened {
                        owner: "ann".into()
                    },
                    deposit(5)
                ]
            ),
            Ok(2)
        );
        s.append(
            "b",
            0,
            vec![AccountEvent::AccountOpened {
                owner: "bob".into(),
            }],
        )
        .unwrap();
        let a = s.read_stream("a");
        assert_eq!(
            (a[1].version, a[1].position, a[1].event.type_name()),
            (2, 2, "MoneyDeposited")
        );
        let all = s.read_all(2);
        assert_eq!(
            (all.len(), all[0].stream_id.as_str(), all[0].position),
            (1, "b", 3)
        );
        assert!(s.read_stream("nope").is_empty() && s.read_all(9).is_empty());
        assert_eq!(s.append("a", 2, vec![]), Err(EventStoreError::EmptyAppend));
    }

    #[test]
    fn append_with_wrong_expected_version_conflicts() {
        let mut s = EventStore::new();
        s.append("a", 0, vec![deposit(1)]).unwrap();
        assert_eq!(
            s.append("a", 0, vec![deposit(2)]),
            Err(EventStoreError::ConcurrencyConflict {
                stream_id: "a".into(),
                expected: 0,
                actual: 1
            })
        );
        assert_eq!(s.version("a"), 1);
    }

    #[test]
    fn state_is_rebuilt_by_replay() {
        let mut accounts = AccountService::default();
        assert_eq!(accounts.open_account("a1", "ann"), Ok(1));
        assert_eq!(accounts.deposit("a1", 5_000), Ok(2));
        assert_eq!(accounts.withdraw("a1", 1_200), Ok(3));
        let state = accounts.load("a1");
        assert_eq!(
            state,
            BankAccount {
                account_id: "a1".into(),
                owner: "ann".into(),
                balance_cents: 3_800,
                is_open: true,
                version: 3
            }
        );
        assert_eq!(
            accounts.history("a1"),
            ["AccountOpened", "MoneyDeposited", "MoneyWithdrawn"]
        );
    }

    #[test]
    fn no_overdraft_but_whole_balance_is_fine() {
        let mut accounts = AccountService::default();
        accounts.open_account("a1", "ann").unwrap();
        accounts.deposit("a1", 1_000).unwrap();
        assert_eq!(
            accounts.withdraw("a1", 1_001),
            Err(AccountError::InsufficientFunds {
                balance: 1_000,
                requested: 1_001
            })
        );
        assert_eq!(accounts.withdraw("a1", 1_000), Ok(3));
        assert_eq!(accounts.balance("a1"), Ok(0));
    }

    #[test]
    fn amounts_must_be_positive() {
        let mut accounts = AccountService::default();
        accounts.open_account("a1", "ann").unwrap();
        for amount in [0, -5] {
            assert_eq!(
                accounts.deposit("a1", amount),
                Err(AccountError::InvalidAmount(amount))
            );
            assert_eq!(
                accounts.withdraw("a1", amount),
                Err(AccountError::InvalidAmount(amount))
            );
        }
        assert_eq!(accounts.store().version("a1"), 1);
    }

    #[test]
    fn unknown_and_closed_accounts_reject_commands() {
        let mut accounts = AccountService::default();
        assert_eq!(
            accounts.deposit("ghost", 1),
            Err(AccountError::UnknownAccount("ghost".into()))
        );
        assert_eq!(
            accounts.balance("ghost"),
            Err(AccountError::UnknownAccount("ghost".into()))
        );
        assert!(accounts.history("ghost").is_empty());
        accounts.open_account("a1", "ann").unwrap();
        accounts.deposit("a1", 1).unwrap();
        assert_eq!(
            accounts.close_account("a1"),
            Err(AccountError::NonZeroBalance(1))
        );
        accounts.withdraw("a1", 1).unwrap();
        accounts.close_account("a1").unwrap();
        let closed = Err(AccountError::AccountClosed("a1".into()));
        assert_eq!(accounts.deposit("a1", 1), closed);
        assert_eq!(accounts.close_account("a1"), closed);
        assert_eq!(
            accounts.open_account("a1", "bob"),
            Err(AccountError::AccountExists("a1".into()))
        );
        assert_eq!(accounts.balance("a1"), Ok(0));
    }

    #[test]
    fn decisions_do_not_change_state() {
        let mut accounts = AccountService::default();
        accounts.open_account("a1", "ann").unwrap();
        let account = accounts.load("a1");
        assert_eq!(account.deposit(5), Ok(vec![deposit(5)]));
        assert_eq!(account.balance_cents, 0);
        assert_eq!(accounts.store().version("a1"), 1);
    }
}
