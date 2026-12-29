//! An external API with a side effect the pipeline cannot roll back: a
//! card network that charges, or a mail provider that sends. Its calls
//! cannot join the ledger's local transaction or the broker's
//! transaction, so a consumer that is redelivered a message, or that
//! retries after a timeout, calls it again. Only the API itself can make
//! the second call harmless: with an **idempotency key**.
//!
//! The model follows how payment APIs document it (Stripe is the
//! well-known example): the first request with a key is executed and its
//! response stored under the key together with a fingerprint of the
//! request; a later request with the same key and the same fingerprint gets
//! the stored response (no second charge); the same key with a different
//! request is refused (`Conflict`), because it is a client bug, not a
//! retry; keys are kept for a limited time ([`ExternalApi::key_ttl_ms`]),
//! after which a retry is a new request.
//!
//! Author: Animesh Kumar Dubey

use std::collections::{BTreeMap, VecDeque};

/// One effect the API performed (a charge, an email).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Effect {
    /// The API's id for it (`ch_1`, `em_1`, ...).
    pub id: String,
    /// The key it was requested with, if any.
    pub key: Option<String>,
    /// What it was for (account or recipient).
    pub target: String,
    /// Amount in cents (0 for an email).
    pub amount: i64,
    /// When (virtual ms).
    pub at_ms: u64,
}

/// The answer to one call.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ApiResult {
    /// The effect happened now.
    Done(String),
    /// The key was seen with the same request: the stored response, no new effect.
    Replayed(String),
    /// The key was seen with a different request.
    Conflict,
}

impl ApiResult {
    /// The effect id, if any.
    pub fn effect_id(&self) -> Option<&str> {
        match self {
            ApiResult::Done(id) | ApiResult::Replayed(id) => Some(id),
            ApiResult::Conflict => None,
        }
    }
}

#[derive(Debug, Clone)]
struct Stored {
    fingerprint: String,
    effect: String,
    at_ms: u64,
}

/// The external API.
#[derive(Debug, Clone)]
pub struct ExternalApi {
    prefix: &'static str,
    effects: Vec<Effect>,
    keys: BTreeMap<String, Stored>,
    expiry: VecDeque<(u64, String)>,
    /// How long a key is remembered (24 h by default), on the caller's clock.
    pub key_ttl_ms: u64,
    /// Calls answered from a stored key.
    pub replays: u64,
    /// Calls refused because a key was reused for a different request.
    pub conflicts: u64,
    /// Every call.
    pub calls: u64,
}

/// One day in milliseconds.
pub const DAY_MS: u64 = 24 * 3_600_000;

impl ExternalApi {
    /// An API whose effect ids start with `prefix` (`ch` for charges).
    pub fn new(prefix: &'static str) -> Self {
        ExternalApi {
            prefix,
            effects: Vec::new(),
            keys: BTreeMap::new(),
            expiry: VecDeque::new(),
            key_ttl_ms: DAY_MS,
            replays: 0,
            conflicts: 0,
            calls: 0,
        }
    }

    /// Request the effect. `key` is the idempotency key (`None`: no key).
    pub fn call(&mut self, key: Option<&str>, target: &str, amount: i64, now_ms: u64) -> ApiResult {
        self.calls += 1;
        let fingerprint = format!("{target}:{amount}");
        if let Some(k) = key {
            // Forget keys older than the TTL (oldest first, so this is
            // cheap however many keys are held).
            while let Some((at, _)) = self.expiry.front() {
                if now_ms.saturating_sub(*at) < self.key_ttl_ms {
                    break;
                }
                let (at, old) = self.expiry.pop_front().expect("non-empty");
                if self.keys.get(&old).is_some_and(|s| s.at_ms == at) {
                    self.keys.remove(&old);
                }
            }
            if let Some(s) = self.keys.get(k) {
                if s.fingerprint != fingerprint {
                    self.conflicts += 1;
                    return ApiResult::Conflict;
                }
                self.replays += 1;
                return ApiResult::Replayed(s.effect.clone());
            }
        }
        let id = format!("{}_{}", self.prefix, self.effects.len() + 1);
        self.effects.push(Effect {
            id: id.clone(),
            key: key.map(str::to_string),
            target: target.to_string(),
            amount,
            at_ms: now_ms,
        });
        if let Some(k) = key {
            self.expiry.push_back((now_ms, k.to_string()));
            self.keys.insert(
                k.to_string(),
                Stored {
                    fingerprint,
                    effect: id.clone(),
                    at_ms: now_ms,
                },
            );
        }
        ApiResult::Done(id)
    }

    /// Every effect performed.
    pub fn effects(&self) -> &[Effect] {
        &self.effects
    }

    /// Keys currently remembered.
    pub fn keys_held(&self) -> usize {
        self.keys.len()
    }

    /// Sum of all charged amounts.
    pub fn total(&self) -> i64 {
        self.effects.iter().map(|e| e.amount).sum()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keys_turn_retries_into_replays() {
        let mut api = ExternalApi::new("ch");
        assert_eq!(
            api.call(Some("p-1"), "acct", 500, 0),
            ApiResult::Done("ch_1".into())
        );
        assert_eq!(
            api.call(Some("p-1"), "acct", 500, 10),
            ApiResult::Replayed("ch_1".into())
        );
        assert_eq!(api.call(Some("p-1"), "acct", 900, 20), ApiResult::Conflict);
        assert_eq!(
            api.call(None, "acct", 500, 30),
            ApiResult::Done("ch_2".into())
        );
        assert_eq!(
            api.call(None, "acct", 500, 40),
            ApiResult::Done("ch_3".into())
        );
        assert_eq!((api.effects().len(), api.total()), (3, 1_500));
        assert_eq!((api.replays, api.conflicts, api.calls), (1, 1, 5));
        assert_eq!(ApiResult::Conflict.effect_id(), None);
    }

    #[test]
    fn keys_expire() {
        let mut api = ExternalApi::new("em");
        api.key_ttl_ms = 100;
        api.call(Some("k"), "bob", 0, 0);
        assert_eq!(api.keys_held(), 1);
        assert_eq!(
            api.call(Some("k"), "bob", 0, 99),
            ApiResult::Replayed("em_1".into())
        );
        assert_eq!(
            api.call(Some("k"), "bob", 0, 100),
            ApiResult::Done("em_2".into())
        );
        assert_eq!(api.effects()[1].key.as_deref(), Some("k"));
    }
}
