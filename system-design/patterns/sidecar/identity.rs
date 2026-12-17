//! Workload identity between sidecars: the mTLS stand-in.
//!
//! In a mesh every pod has an identity (a SPIFFE id such as
//! `spiffe://mesh.local/ns/shop/sa/orders`), and the sidecars prove it to
//! each other on every connection with mutual TLS. The application never
//! sees a certificate: the sidecar that accepted the connection tells it who
//! the verified peer is.
//!
//! This lesson has no TLS library, so the sidecar that sends a request adds
//! an [`IDENTITY_HEADER`] holding its identity, an issue and an expiry time
//! and the id of the key it signed with, signed with HMAC-SHA-256 under a
//! key shared by the mesh ([`KeyRing`]). The receiving sidecar checks the
//! key, the signature and the times, removes the header, and passes the
//! verified identity to the app in [`PEER_HEADER`] (as Envoy does with
//! `x-forwarded-client-cert`). An [`AuthzPolicy`] then decides which
//! identities may call which paths.
//!
//! What carries over to real mTLS:
//!
//! * **Keys rotate.** A verifier must trust the new key before any signer
//!   uses it, and keep trusting the old one until every token signed with
//!   it has expired. [`rotation_drill`] shows the naive rotation failing
//!   requests and the staged one (trust, then sign, then retire) failing
//!   none.
//! * **Clocks are skewed.** Times are checked with a tolerance
//!   ([`KeyRing::max_skew_ms`]).
//! * **The app must trust only the sidecar.** A peer header that arrives
//!   from outside is removed, or a caller could claim any identity
//!   (`regression_spoofed_peer_header_reaches_app`).
//!
//! Author: Animesh Kumar Dubey

use crate::crypto::{ct_eq, hex, hmac_sha256, unhex};

/// Header that carries the signed identity between sidecars (the client
/// certificate of real mTLS).
pub const IDENTITY_HEADER: &str = "x-mesh-identity";
/// Header the sidecar sets on requests to its app: the verified peer.
pub const PEER_HEADER: &str = "x-mesh-peer";
/// The trust domain of every identity in this lesson.
pub const TRUST_DOMAIN: &str = "spiffe://mesh.local";

/// The SPIFFE id of service account `sa` in namespace `ns`.
pub fn spiffe(ns: &str, sa: &str) -> String {
    format!("{TRUST_DOMAIN}/ns/{ns}/sa/{sa}")
}

/// Why a token was refused. Each is a bounded metric label.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AuthError {
    /// No identity header (a plain-text caller, or one outside the mesh).
    Missing,
    /// Not a token of this format.
    Malformed,
    /// Signed with a key this sidecar has never been given.
    UnknownKey,
    /// Signed with a key that has been retired.
    KeyRetired,
    /// The signature does not match (tampered, or a different secret).
    BadSignature,
    /// Past its expiry (beyond the allowed skew).
    Expired,
    /// Issued in the future (beyond the allowed skew).
    NotYetValid,
}

impl AuthError {
    /// The metric label.
    pub fn as_str(self) -> &'static str {
        match self {
            AuthError::Missing => "missing",
            AuthError::Malformed => "malformed",
            AuthError::UnknownKey => "unknown_key",
            AuthError::KeyRetired => "key_retired",
            AuthError::BadSignature => "bad_signature",
            AuthError::Expired => "expired",
            AuthError::NotYetValid => "not_yet_valid",
        }
    }

    /// Every reason, for tests and for rendering zero-valued series.
    pub const ALL: [AuthError; 7] = [
        AuthError::Missing,
        AuthError::Malformed,
        AuthError::UnknownKey,
        AuthError::KeyRetired,
        AuthError::BadSignature,
        AuthError::Expired,
        AuthError::NotYetValid,
    ];
}

/// A verified caller.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Peer {
    /// The SPIFFE id.
    pub identity: String,
    /// The key it was signed with.
    pub kid: String,
    /// When the token expires.
    pub expires_ms: u64,
}

#[derive(Debug, Clone)]
struct Key {
    kid: String,
    secret: Vec<u8>,
    retire_at_ms: Option<u64>,
}

/// The keys one sidecar trusts, and the one it signs with.
///
/// Rotation in three steps, each pushed to every sidecar before the next:
/// [`KeyRing::trust`] the new key, [`KeyRing::sign_with`] it, then
/// [`KeyRing::retire`] the old one after the longest token lifetime.
#[derive(Debug, Clone)]
pub struct KeyRing {
    keys: Vec<Key>,
    signing: String,
    /// Clock skew tolerated on issue and expiry times.
    pub max_skew_ms: u64,
}

impl KeyRing {
    /// A ring that trusts and signs with one key.
    pub fn new(kid: &str, secret: &[u8]) -> Self {
        KeyRing {
            keys: vec![Key {
                kid: kid.to_string(),
                secret: secret.to_vec(),
                retire_at_ms: None,
            }],
            signing: kid.to_string(),
            max_skew_ms: 2_000,
        }
    }

    /// Trust `kid` for verification (not for signing yet). Replaces the
    /// secret if the key is already known.
    pub fn trust(&mut self, kid: &str, secret: &[u8]) {
        if let Some(k) = self.keys.iter_mut().find(|k| k.kid == kid) {
            k.secret = secret.to_vec();
            k.retire_at_ms = None;
        } else {
            self.keys.push(Key {
                kid: kid.to_string(),
                secret: secret.to_vec(),
                retire_at_ms: None,
            });
        }
    }

    /// Sign with `kid` from now on. False if the key is not trusted.
    pub fn sign_with(&mut self, kid: &str) -> bool {
        if self.keys.iter().any(|k| k.kid == kid) {
            self.signing = kid.to_string();
            true
        } else {
            false
        }
    }

    /// Stop accepting `kid` from `at_ms` on.
    pub fn retire(&mut self, kid: &str, at_ms: u64) {
        if let Some(k) = self.keys.iter_mut().find(|k| k.kid == kid) {
            k.retire_at_ms = Some(at_ms);
        }
    }

    /// The naive rotation: sign with a new key at once and forget the old
    /// one. Every peer that has not received the new key yet rejects this
    /// sidecar's tokens, and this sidecar rejects theirs.
    pub fn rotate_in_one_step(&mut self, kid: &str, secret: &[u8]) {
        let old = self.signing.clone();
        self.trust(kid, secret);
        self.sign_with(kid);
        self.keys.retain(|k| k.kid != old);
    }

    /// The key used for signing.
    pub fn signing_kid(&self) -> &str {
        &self.signing
    }

    /// The trusted key ids, with their retirement time.
    pub fn trusted(&self) -> Vec<(String, Option<u64>)> {
        self.keys
            .iter()
            .map(|k| (k.kid.clone(), k.retire_at_ms))
            .collect()
    }

    /// A token for `identity`, valid from `now_ms` for `ttl_ms`.
    pub fn mint(&self, identity: &str, now_ms: u64, ttl_ms: u64) -> String {
        let key = self
            .keys
            .iter()
            .find(|k| k.kid == self.signing)
            .expect("the signing key is always trusted");
        let body = format!(
            "v1;id={identity};iat={now_ms};exp={};kid={}",
            now_ms + ttl_ms,
            key.kid
        );
        let sig = hmac_sha256(&key.secret, body.as_bytes());
        format!("{body};sig={}", hex(&sig))
    }

    /// Check a token at `now_ms`. The signature is checked before the times,
    /// so a tampered expiry is reported as a bad signature.
    pub fn verify(&self, token: &str, now_ms: u64) -> Result<Peer, AuthError> {
        let (body, sig) = token.rsplit_once(";sig=").ok_or(AuthError::Malformed)?;
        let mut it = body.split(';');
        let field = |part: Option<&str>, name: &str| -> Result<String, AuthError> {
            part.and_then(|p| p.strip_prefix(name))
                .and_then(|v| v.strip_prefix('='))
                .map(str::to_string)
                .ok_or(AuthError::Malformed)
        };
        if it.next() != Some("v1") {
            return Err(AuthError::Malformed);
        }
        let identity = field(it.next(), "id")?;
        let iat: u64 = field(it.next(), "iat")?
            .parse()
            .map_err(|_| AuthError::Malformed)?;
        let exp: u64 = field(it.next(), "exp")?
            .parse()
            .map_err(|_| AuthError::Malformed)?;
        let kid = field(it.next(), "kid")?;
        if it.next().is_some() || !identity.starts_with("spiffe://") || exp < iat {
            return Err(AuthError::Malformed);
        }
        let sig = unhex(sig).ok_or(AuthError::Malformed)?;
        let key = self
            .keys
            .iter()
            .find(|k| k.kid == kid)
            .ok_or(AuthError::UnknownKey)?;
        if key.retire_at_ms.is_some_and(|t| t <= now_ms) {
            return Err(AuthError::KeyRetired);
        }
        if !ct_eq(&hmac_sha256(&key.secret, body.as_bytes()), &sig) {
            return Err(AuthError::BadSignature);
        }
        if iat > now_ms + self.max_skew_ms {
            return Err(AuthError::NotYetValid);
        }
        if exp + self.max_skew_ms <= now_ms {
            return Err(AuthError::Expired);
        }
        Ok(Peer {
            identity,
            kid,
            expires_ms: exp,
        })
    }
}

/// One authorization rule: callers allowed on a path prefix. `"*"` allows
/// any authenticated identity.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Rule {
    /// Path prefix, for example `/inventory/`.
    pub prefix: String,
    /// Identities allowed.
    pub allow: Vec<String>,
}

/// Which identities may call which paths of this app (default deny: a path
/// that matches no rule is refused).
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct AuthzPolicy {
    /// The rules; the longest matching prefix wins.
    pub rules: Vec<Rule>,
}

impl AuthzPolicy {
    /// A policy with one rule.
    pub fn allow(prefix: &str, identities: &[&str]) -> Self {
        AuthzPolicy::default().and(prefix, identities)
    }

    /// Add a rule.
    pub fn and(mut self, prefix: &str, identities: &[&str]) -> Self {
        self.rules.push(Rule {
            prefix: prefix.to_string(),
            allow: identities.iter().map(|s| s.to_string()).collect(),
        });
        self
    }

    /// The matched prefix if `peer` may call `path`; `Err(prefix or
    /// "none")` if not. The prefix is used as a bounded metric label.
    pub fn check(&self, path: &str, peer: &str) -> Result<String, String> {
        let rule = self
            .rules
            .iter()
            .filter(|r| path.starts_with(&r.prefix))
            .max_by_key(|r| r.prefix.len());
        match rule {
            None => Err("none".into()),
            Some(r) if r.allow.iter().any(|a| a == "*" || a == peer) => Ok(r.prefix.clone()),
            Some(r) => Err(r.prefix.clone()),
        }
    }
}

/// The result of [`rotation_drill`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RotationReport {
    /// "staged" or "one step".
    pub plan: &'static str,
    /// Requests sent (both directions).
    pub requests: u64,
    /// Requests refused by the receiving sidecar.
    pub refused: u64,
    /// Refusals by reason.
    pub by_reason: Vec<(&'static str, u64)>,
    /// (time, event) of the rotation steps as each sidecar applied them.
    pub steps: Vec<(u64, String)>,
}

/// Rotate the mesh key from `k1` to `k2` while two sidecars (orders and
/// inventory) call each other every 50 ms for 3 s. The control plane
/// reaches orders at once and inventory 400 ms later (a slow push).
///
/// * **one step**: each sidecar switches to `k2` and drops `k1` when the
///   push reaches it. For 400 ms they have no key in common.
/// * **staged**: at 0 ms both are told to trust `k2` (inventory learns it at
///   400 ms); at 1,000 ms, after every sidecar has acknowledged, both sign
///   with `k2` (inventory at 1,400 ms); `k1` is retired at 2,500 ms, after
///   the 1,000 ms token lifetime.
pub fn rotation_drill(staged: bool) -> RotationReport {
    const TTL: u64 = 1_000;
    const DELAY: u64 = 400;
    let (k1, k2): (&[u8], &[u8]) = (b"mesh-key-1-secret", b"mesh-key-2-secret");
    let mut orders = KeyRing::new("k1", k1);
    let mut inventory = KeyRing::new("k1", k1);
    let (id_o, id_i) = (spiffe("shop", "orders"), spiffe("shop", "inventory"));
    // (time, which sidecar: 0 orders 1 inventory, action)
    let mut plan: Vec<(u64, usize, &'static str)> = if staged {
        vec![
            (0, 0, "trust k2"),
            (DELAY, 1, "trust k2"),
            (1_000, 0, "sign with k2"),
            (1_000 + DELAY, 1, "sign with k2"),
            (2_500, 0, "retire k1"),
            (2_500 + DELAY, 1, "retire k1"),
        ]
    } else {
        vec![(0, 0, "rotate to k2"), (DELAY, 1, "rotate to k2")]
    };
    plan.sort();
    let mut report = RotationReport {
        plan: if staged { "staged" } else { "one step" },
        requests: 0,
        refused: 0,
        by_reason: Vec::new(),
        steps: Vec::new(),
    };
    let mut reasons: Vec<(&'static str, u64)> = Vec::new();
    let mut next = 0;
    for now in (0..3_000).step_by(50) {
        while next < plan.len() && plan[next].0 <= now {
            let (t, who, action) = plan[next];
            let ring = if who == 0 {
                &mut orders
            } else {
                &mut inventory
            };
            match action {
                "trust k2" => ring.trust("k2", k2),
                "sign with k2" => {
                    ring.sign_with("k2");
                }
                "retire k1" => ring.retire("k1", t),
                _ => ring.rotate_in_one_step("k2", k2),
            }
            let name = if who == 0 { "orders" } else { "inventory" };
            report.steps.push((t, format!("{name}: {action}")));
            next += 1;
        }
        for (from, to, id) in [(&orders, &inventory, &id_o), (&inventory, &orders, &id_i)] {
            report.requests += 1;
            let token = from.mint(id, now, TTL);
            if let Err(e) = to.verify(&token, now) {
                report.refused += 1;
                match reasons.iter_mut().find(|(r, _)| *r == e.as_str()) {
                    Some((_, n)) => *n += 1,
                    None => reasons.push((e.as_str(), 1)),
                }
            }
        }
    }
    report.by_reason = reasons;
    report
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ring() -> KeyRing {
        KeyRing::new("k1", b"secret-1")
    }

    #[test]
    fn a_minted_token_verifies_and_names_the_peer() {
        let r = ring();
        let id = spiffe("shop", "orders");
        let t = r.mint(&id, 10_000, 60_000);
        assert!(t.starts_with(
            "v1;id=spiffe://mesh.local/ns/shop/sa/orders;iat=10000;exp=70000;kid=k1;sig="
        ));
        let p = r.verify(&t, 20_000).unwrap();
        assert_eq!(
            (p.identity.as_str(), p.kid.as_str(), p.expires_ms),
            (id.as_str(), "k1", 70_000)
        );
    }

    #[test]
    fn every_kind_of_bad_token_is_refused_with_its_reason() {
        let r = ring();
        let t = r.mint(&spiffe("shop", "orders"), 10_000, 60_000);
        // Tampered identity, and a tampered expiry: the signature catches both.
        let forged = t.replace("sa/orders", "sa/admin");
        assert_eq!(r.verify(&forged, 20_000), Err(AuthError::BadSignature));
        let longer = t.replace("exp=70000", "exp=99999999");
        assert_eq!(r.verify(&longer, 20_000), Err(AuthError::BadSignature));
        // A different secret under the same key id.
        let other = KeyRing::new("k1", b"other").mint(&spiffe("shop", "orders"), 10_000, 60_000);
        assert_eq!(r.verify(&other, 20_000), Err(AuthError::BadSignature));
        assert_eq!(r.verify("garbage", 0), Err(AuthError::Malformed));
        assert_eq!(
            r.verify("v1;id=x;iat=1;exp=2;kid=k1;sig=00", 0),
            Err(AuthError::Malformed)
        );
        assert_eq!(
            r.verify(&t.replace(";sig=", ";sig=zz"), 20_000),
            Err(AuthError::Malformed)
        );
        let unknown = KeyRing::new("k9", b"secret-1").mint(&spiffe("shop", "o"), 10_000, 60_000);
        assert_eq!(r.verify(&unknown, 20_000), Err(AuthError::UnknownKey));
        // Times, with 2 s of skew allowed either way.
        assert!(r.verify(&t, 71_999).is_ok());
        assert_eq!(r.verify(&t, 72_000), Err(AuthError::Expired));
        assert!(r.verify(&t, 8_000).is_ok());
        assert_eq!(r.verify(&t, 7_999), Err(AuthError::NotYetValid));
        assert_eq!(AuthError::ALL.len(), 7);
    }

    #[test]
    fn staged_rotation_keeps_old_tokens_valid_until_retired() {
        let mut r = ring();
        let old = r.mint(&spiffe("shop", "o"), 1_000, 10_000);
        r.trust("k2", b"secret-2");
        assert_eq!(r.signing_kid(), "k1", "trusting does not switch signing");
        assert!(r.sign_with("k2"));
        assert!(!r.sign_with("k7"), "cannot sign with an untrusted key");
        let new = r.mint(&spiffe("shop", "o"), 2_000, 10_000);
        assert!(new.contains(";kid=k2;"));
        assert!(r.verify(&old, 3_000).is_ok() && r.verify(&new, 3_000).is_ok());
        r.retire("k1", 5_000);
        assert!(r.verify(&old, 4_999).is_ok());
        assert_eq!(r.verify(&old, 5_000), Err(AuthError::KeyRetired));
        assert!(r.verify(&new, 5_000).is_ok());
        assert_eq!(
            r.trusted(),
            vec![("k1".into(), Some(5_000)), ("k2".into(), None)]
        );
    }

    #[test]
    fn the_rotation_drill_fails_only_the_naive_plan() {
        let naive = rotation_drill(false);
        let staged = rotation_drill(true);
        assert_eq!((naive.requests, staged.requests), (120, 120));
        assert_eq!(staged.refused, 0, "{staged:?}");
        // 400 ms with no key in common: 8 ticks x 2 directions.
        assert_eq!(naive.refused, 16, "{naive:?}");
        assert_eq!(naive.by_reason, vec![("unknown_key", 16)]);
    }

    #[test]
    fn authorization_is_default_deny_with_longest_prefix() {
        let orders = spiffe("shop", "orders");
        let p = AuthzPolicy::allow("/inventory/", &[&orders])
            .and("/inventory/admin/", &[])
            .and("/public/", &["*"]);
        assert_eq!(
            p.check("/inventory/items/1", &orders),
            Ok("/inventory/".into())
        );
        assert_eq!(
            p.check("/inventory/items/1", &spiffe("shop", "web")),
            Err("/inventory/".into())
        );
        assert_eq!(
            p.check("/inventory/admin/x", &orders),
            Err("/inventory/admin/".into())
        );
        assert_eq!(
            p.check("/public/x", &spiffe("a", "b")),
            Ok("/public/".into())
        );
        assert_eq!(p.check("/other", &orders), Err("none".into()));
    }
}
