//! # Feature Flags
//!
//! Decide per user, at run time, whether a feature is on, and say why.
//! Shipping code and releasing a feature become two separate steps: the code
//! is deployed dark behind a flag, and the flag is opened to testers, a
//! country or a percentage of users without another deploy. Evaluation
//! follows one fixed order, and the first rule that applies decides:
//!
//! 1. unknown flag          -> the caller's default   ([`Reason::UnknownFlag`])
//! 2. kill switch (off)     -> false                  ([`Reason::KillSwitch`])
//! 3. user on the allowlist -> true                   ([`Reason::Allowlist`])
//! 4. user on the denylist  -> false                  ([`Reason::Denylist`])
//! 5. first attribute rule that matches -> its value  ([`Reason::Rule`])
//! 6. percentage rollout    -> true                   ([`Reason::Rollout`])
//! 7. the flag's default value                        ([`Reason::Default`])
//!
//! The rollout buckets `"<flag>:<user>"` with the canary lesson's FNV-1a
//! [`stable_bucket`], so two flags at 30 % pick different users while each
//! user stays put. Behaviour matches
//! `designpatterns/fixtures/regression/featureflags.json`.
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

use crate::microservices::canary::stable_bucket;

/// Why an evaluation returned its value.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Reason {
    /// The flag is killed.
    KillSwitch,
    /// The user is on the allowlist.
    Allowlist,
    /// The user is on the denylist.
    Denylist,
    /// An attribute rule matched.
    Rule,
    /// The user's bucket is inside the rollout.
    Rollout,
    /// Nothing matched: the flag's default value.
    Default,
    /// The flag does not exist: the caller's default.
    UnknownFlag,
}

impl Reason {
    /// Every reason, in evaluation order (unknown flag last, as in the fixtures).
    pub const ALL: [Reason; 7] = [
        Reason::KillSwitch,
        Reason::Allowlist,
        Reason::Denylist,
        Reason::Rule,
        Reason::Rollout,
        Reason::Default,
        Reason::UnknownFlag,
    ];

    /// The fixture spelling, e.g. `"kill_switch"`.
    pub fn as_str(self) -> &'static str {
        match self {
            Reason::KillSwitch => "kill_switch",
            Reason::Allowlist => "allowlist",
            Reason::Denylist => "denylist",
            Reason::Rule => "rule",
            Reason::Rollout => "rollout",
            Reason::Default => "default",
            Reason::UnknownFlag => "unknown_flag",
        }
    }
}

impl fmt::Display for Reason {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// An invalid definition or an operation on a flag that does not exist.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum FlagError {
    /// The definition has an empty name.
    EmptyName,
    /// A flag with this name already exists.
    Duplicate(String),
    /// A rollout percentage outside 0..=100.
    BadPercent(i32),
    /// No flag with this name.
    UnknownFlag(String),
}

impl fmt::Display for FlagError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            FlagError::EmptyName => f.write_str("flag name must not be empty"),
            FlagError::Duplicate(n) => write!(f, "flag {n:?} already exists"),
            FlagError::BadPercent(p) => write!(f, "rollout percent must be in 0..=100, got {p}"),
            FlagError::UnknownFlag(n) => write!(f, "unknown flag {n:?}"),
        }
    }
}

impl std::error::Error for FlagError {}

/// Serves `value` when the context attribute `attribute` equals `equals`
/// exactly (case-sensitive).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AttributeRule {
    /// Attribute name, e.g. `"country"`.
    pub attribute: String,
    /// Value to compare with.
    pub equals: String,
    /// Value served when the rule matches.
    pub value: bool,
}

impl AttributeRule {
    /// A rule `attribute == equals -> value`.
    pub fn new(attribute: &str, equals: &str, value: bool) -> Self {
        AttributeRule {
            attribute: attribute.to_string(),
            equals: equals.to_string(),
            value,
        }
    }
}

/// Everything that decides a flag; `enabled: false` is the kill switch.
///
/// Build one with [`FlagDefinition::new`] and struct-update syntax:
/// `FlagDefinition { rollout_percent: 30, ..FlagDefinition::new("x") }`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FlagDefinition {
    /// Unique, non-empty name.
    pub name: String,
    /// False = killed for everybody.
    pub enabled: bool,
    /// Served when no rule decides.
    pub default_value: bool,
    /// User ids that always get true.
    pub allowlist: Vec<String>,
    /// User ids that get false (unless allowlisted).
    pub denylist: Vec<String>,
    /// Checked in order; the first match wins.
    pub rules: Vec<AttributeRule>,
    /// 0..=100. Signed so that an invalid negative value can be rejected
    /// rather than being impossible to express.
    pub rollout_percent: i32,
}

impl FlagDefinition {
    /// An enabled flag with default value false, no lists, no rules, 0 %.
    pub fn new(name: &str) -> Self {
        FlagDefinition {
            name: name.to_string(),
            enabled: true,
            default_value: false,
            allowlist: Vec::new(),
            denylist: Vec::new(),
            rules: Vec::new(),
            rollout_percent: 0,
        }
    }
}

/// Who is asking: a user id (`""` = anonymous) and attributes such as country.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct EvaluationContext {
    /// The user id; empty for anonymous traffic.
    pub user_id: String,
    /// Attributes such as `country`.
    pub attributes: BTreeMap<String, String>,
}

impl EvaluationContext {
    /// A context for `user_id` with no attributes.
    pub fn new(user_id: &str) -> Self {
        EvaluationContext {
            user_id: user_id.to_string(),
            attributes: BTreeMap::new(),
        }
    }

    /// Adds an attribute and returns `self` for chaining.
    pub fn with_attribute(mut self, name: &str, value: &str) -> Self {
        self.attributes.insert(name.to_string(), value.to_string());
        self
    }
}

/// The decided value and the rule that decided it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Evaluation {
    /// Whether the feature is on.
    pub value: bool,
    /// Why.
    pub reason: Reason,
}

/// An in-memory flag store.
///
/// ```
/// use designpatterns::microservices::featureflags::*;
///
/// let mut flags = FeatureFlags::new();
/// flags.define(FlagDefinition {
///     allowlist: vec!["qa-1".to_string()],
///     rules: vec![AttributeRule::new("country", "DE", true)],
///     rollout_percent: 10,
///     ..FlagDefinition::new("new-checkout")
/// }).unwrap();
/// let qa = EvaluationContext::new("qa-1");
/// assert_eq!(flags.evaluate("new-checkout", &qa, false).reason, Reason::Allowlist);
/// let de = EvaluationContext::new("u").with_attribute("country", "DE");
/// assert!(flags.evaluate("new-checkout", &de, false).value);
/// flags.kill("new-checkout").unwrap();                // emergency: off for everybody
/// assert_eq!(flags.evaluate("new-checkout", &qa, true).reason, Reason::KillSwitch);
/// assert_eq!(flags.evaluate("missing", &qa, true).reason, Reason::UnknownFlag);
/// ```
#[derive(Debug, Clone, Default)]
pub struct FeatureFlags {
    flags: BTreeMap<String, FlagDefinition>,
}

fn check_percent(percent: i32) -> Result<(), FlagError> {
    if (0..=100).contains(&percent) {
        Ok(())
    } else {
        Err(FlagError::BadPercent(percent))
    }
}

impl FeatureFlags {
    /// An empty store.
    pub fn new() -> Self {
        Self::default()
    }

    /// Adds a flag.
    pub fn define(&mut self, definition: FlagDefinition) -> Result<(), FlagError> {
        if definition.name.is_empty() {
            return Err(FlagError::EmptyName);
        }
        if self.flags.contains_key(&definition.name) {
            return Err(FlagError::Duplicate(definition.name));
        }
        check_percent(definition.rollout_percent)?;
        self.flags.insert(definition.name.clone(), definition);
        Ok(())
    }

    fn get_mut(&mut self, name: &str) -> Result<&mut FlagDefinition, FlagError> {
        self.flags
            .get_mut(name)
            .ok_or_else(|| FlagError::UnknownFlag(name.to_string()))
    }

    /// Turns the flag off for everybody, whatever the other rules say.
    pub fn kill(&mut self, name: &str) -> Result<(), FlagError> {
        self.get_mut(name)?.enabled = false;
        Ok(())
    }

    /// Undoes [`FeatureFlags::kill`].
    pub fn enable(&mut self, name: &str) -> Result<(), FlagError> {
        self.get_mut(name)?.enabled = true;
        Ok(())
    }

    /// Changes the rollout percentage (0..=100).
    pub fn set_rollout(&mut self, name: &str, percent: i32) -> Result<(), FlagError> {
        let flag = self.get_mut(name)?;
        check_percent(percent)?;
        flag.rollout_percent = percent;
        Ok(())
    }

    /// Decides `name` for `context`; never fails (an unknown flag gives the
    /// caller's `default_value`).
    pub fn evaluate(
        &self,
        name: &str,
        context: &EvaluationContext,
        default_value: bool,
    ) -> Evaluation {
        let decide = |value, reason| Evaluation { value, reason };
        let Some(flag) = self.flags.get(name) else {
            // Code may ship before its flag is created (or after it is deleted):
            // the caller's default keeps it working.
            return decide(default_value, Reason::UnknownFlag);
        };
        if !flag.enabled {
            return decide(false, Reason::KillSwitch);
        }
        let user = context.user_id.as_str();
        // An anonymous user has no identity to list or to bucket.
        if !user.is_empty() && flag.allowlist.iter().any(|u| u == user) {
            return decide(true, Reason::Allowlist);
        }
        if !user.is_empty() && flag.denylist.iter().any(|u| u == user) {
            return decide(false, Reason::Denylist);
        }
        for rule in &flag.rules {
            if context.attributes.get(&rule.attribute) == Some(&rule.equals) {
                return decide(rule.value, Reason::Rule);
            }
        }
        // rollout_percent is validated to 0..=100, so the cast cannot wrap.
        if !user.is_empty()
            && stable_bucket(&format!("{}:{user}", flag.name)) < flag.rollout_percent as u32
        {
            return decide(true, Reason::Rollout);
        }
        decide(flag.default_value, Reason::Default)
    }

    /// Just the value of [`FeatureFlags::evaluate`].
    pub fn is_enabled(&self, name: &str, context: &EvaluationContext, default_value: bool) -> bool {
        self.evaluate(name, context, default_value).value
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn store() -> FeatureFlags {
        let mut flags = FeatureFlags::new();
        flags
            .define(FlagDefinition {
                allowlist: vec!["qa-1".to_string()],
                denylist: vec!["vip-7".to_string()],
                rules: vec![
                    AttributeRule::new("country", "DE", true),
                    AttributeRule::new("plan", "free", false),
                ],
                ..FlagDefinition::new("new-checkout")
            })
            .unwrap();
        flags
    }

    fn ev(value: bool, reason: Reason) -> Evaluation {
        Evaluation { value, reason }
    }

    #[test]
    fn allowlist_and_denylist() {
        let flags = store();
        assert_eq!(
            flags.evaluate("new-checkout", &EvaluationContext::new("qa-1"), false),
            ev(true, Reason::Allowlist)
        );
        let vip = EvaluationContext::new("vip-7").with_attribute("country", "DE");
        assert_eq!(
            flags.evaluate("new-checkout", &vip, true),
            ev(false, Reason::Denylist)
        );
    }

    #[test]
    fn first_matching_rule_wins_and_matching_is_exact() {
        let flags = store();
        let both = EvaluationContext::new("u")
            .with_attribute("plan", "free")
            .with_attribute("country", "DE");
        assert_eq!(
            flags.evaluate("new-checkout", &both, false),
            ev(true, Reason::Rule)
        );
        let free = EvaluationContext::new("u").with_attribute("plan", "free");
        assert_eq!(
            flags.evaluate("new-checkout", &free, true),
            ev(false, Reason::Rule)
        );
        let lower = EvaluationContext::new("u").with_attribute("country", "de");
        assert_eq!(
            flags.evaluate("new-checkout", &lower, false),
            ev(false, Reason::Default)
        );
    }

    #[test]
    fn kill_switch_overrides_everything() {
        let mut flags = store();
        flags.kill("new-checkout").unwrap();
        assert_eq!(
            flags.evaluate("new-checkout", &EvaluationContext::new("qa-1"), true),
            ev(false, Reason::KillSwitch)
        );
        flags.enable("new-checkout").unwrap();
        assert!(flags.is_enabled("new-checkout", &EvaluationContext::new("qa-1"), false));
    }

    #[test]
    fn rollout_of_100_and_0() {
        let mut flags = store();
        flags.set_rollout("new-checkout", 100).unwrap();
        assert_eq!(
            flags.evaluate("new-checkout", &EvaluationContext::new("user-3"), false),
            ev(true, Reason::Rollout)
        );
        assert_eq!(
            flags.evaluate("new-checkout", &EvaluationContext::default(), false),
            ev(false, Reason::Default)
        );
        flags.set_rollout("new-checkout", 0).unwrap();
        assert_eq!(
            flags
                .evaluate("new-checkout", &EvaluationContext::new("user-3"), false)
                .reason,
            Reason::Default
        );
    }

    #[test]
    fn rollout_follows_the_flag_user_bucket() {
        let mut flags = FeatureFlags::new();
        flags
            .define(FlagDefinition {
                rollout_percent: 40,
                ..FlagDefinition::new("f")
            })
            .unwrap();
        for i in 0..50 {
            let user = format!("user-{i}");
            let expected = stable_bucket(&format!("f:{user}")) < 40;
            assert_eq!(
                flags.is_enabled("f", &EvaluationContext::new(&user), false),
                expected,
                "{user}"
            );
        }
    }

    #[test]
    fn flag_default_and_caller_default() {
        let mut flags = FeatureFlags::new();
        flags
            .define(FlagDefinition {
                default_value: true,
                ..FlagDefinition::new("beta")
            })
            .unwrap();
        assert_eq!(
            flags.evaluate("beta", &EvaluationContext::new("u"), false),
            ev(true, Reason::Default)
        );
        assert_eq!(
            flags.evaluate("ghost", &EvaluationContext::new("u"), true),
            ev(true, Reason::UnknownFlag)
        );
    }

    #[test]
    fn invalid_definitions_and_unknown_flags() {
        let mut flags = store();
        assert_eq!(
            flags.define(FlagDefinition::new("")),
            Err(FlagError::EmptyName)
        );
        assert_eq!(
            flags.define(FlagDefinition::new("new-checkout")),
            Err(FlagError::Duplicate("new-checkout".to_string()))
        );
        for p in [-1, 101] {
            assert_eq!(
                flags.define(FlagDefinition {
                    rollout_percent: p,
                    ..FlagDefinition::new("x")
                }),
                Err(FlagError::BadPercent(p))
            );
        }
        assert!(flags.kill("nope").is_err());
        assert!(flags.enable("nope").is_err());
        assert_eq!(
            flags.set_rollout("nope", 5),
            Err(FlagError::UnknownFlag("nope".to_string()))
        );
        assert_eq!(
            flags.set_rollout("new-checkout", 150),
            Err(FlagError::BadPercent(150))
        );
    }

    #[test]
    fn reason_strings() {
        let names: Vec<_> = Reason::ALL.iter().map(|r| r.as_str()).collect();
        assert_eq!(
            names,
            [
                "kill_switch",
                "allowlist",
                "denylist",
                "rule",
                "rollout",
                "default",
                "unknown_flag"
            ]
        );
    }
}
