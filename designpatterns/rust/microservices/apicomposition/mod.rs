//! # API Composition
//!
//! One query is answered by calling several services and joining their
//! results in memory. Here `GET /orders/{order_id}` is composed from:
//!
//! | Part (in this order) | Downstream call | Required |
//! |---|---|---|
//! | `user` | [`UserService::get_user`] | yes |
//! | `order` | [`OrderService::get_order`] | yes |
//! | `recommendations` | [`RecommendationService::recommend`] | no |
//!
//! Two rules make a composer predictable:
//!
//! * **Every part is called exactly once**, in registration order, whatever
//!   happened to the others. In production the calls are a parallel fan-out
//!   (threads or async tasks joined at the end), so the latency is the
//!   slowest call, not the sum. This version runs them one after another so
//!   tests are deterministic, with the same semantics: failures are judged
//!   only after every call has returned.
//! * **Required vs optional.** A failed required part fails the request with
//!   a [`CompositionError`] naming the first failed required part. A failed
//!   optional part gives a partial result: it is absent from the values and
//!   listed in [`Composition::errors`].
//!
//! Behaviour matches `designpatterns/fixtures/regression/apicomposition.json`.
//!
//! Author: Animesh Kumar Dubey

use std::any::Any;
use std::collections::BTreeMap;
use std::fmt;

/// A downstream call's outcome; the error is a human-readable message.
pub type CallResult<T> = Result<T, String>;

/// One optional part that failed, and why.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PartFailure {
    /// The part's name.
    pub part: String,
    /// The downstream error message.
    pub message: String,
}

/// Why a composition could not be built.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CompositionError {
    /// A required part failed (the first one, in part order).
    RequiredPartFailed {
        /// The part's name.
        part: String,
        /// The downstream error message.
        message: String,
    },
    /// `add_part` was called twice with the same name.
    DuplicatePart(String),
}

impl CompositionError {
    /// The part this error is about.
    pub fn part(&self) -> &str {
        match self {
            CompositionError::RequiredPartFailed { part, .. }
            | CompositionError::DuplicatePart(part) => part,
        }
    }
}

impl fmt::Display for CompositionError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            CompositionError::RequiredPartFailed { part, message } => {
                write!(f, "required part {part} failed: {message}")
            }
            CompositionError::DuplicatePart(part) => write!(f, "duplicate part {part}"),
        }
    }
}

impl std::error::Error for CompositionError {}

/// The result of [`ApiComposer::compose`]: values by part name (failed
/// optional parts absent) and the failed optional parts, in part order.
///
/// Parts return different types, so values are stored as `Box<dyn Any>` and
/// read back with a typed [`Composition::take`].
#[derive(Debug, Default)]
pub struct Composition {
    values: BTreeMap<String, Box<dyn Any>>,
    /// Failed optional parts, in part order.
    pub errors: Vec<PartFailure>,
}

impl Composition {
    /// Whether the part produced a value.
    pub fn has(&self, part: &str) -> bool {
        self.values.contains_key(part)
    }

    /// Removes and returns a part's value, or `None` if the part failed or
    /// its value is not a `T`.
    pub fn take<T: 'static>(&mut self, part: &str) -> Option<T> {
        let value = self.values.remove(part)?;
        value.downcast::<T>().ok().map(|b| *b)
    }
}

type Fetch<'a> = Box<dyn FnOnce() -> CallResult<Box<dyn Any>> + 'a>;

struct Part<'a> {
    name: String,
    required: bool,
    fetch: Fetch<'a>,
}

/// Generic composer: register parts, then compose them.
///
/// ```
/// use designpatterns::microservices::apicomposition::ApiComposer;
/// let mut composer = ApiComposer::new();
/// composer.add_part("user", true, || Ok("Ada".to_string())).unwrap();
/// composer.add_part("recs", false, || Err::<Vec<String>, _>("down".to_string())).unwrap();
/// let mut c = composer.compose().unwrap();
/// assert_eq!(c.take::<String>("user").as_deref(), Some("Ada"));
/// assert_eq!(c.errors[0].part, "recs");
/// ```
#[derive(Default)]
pub struct ApiComposer<'a> {
    parts: Vec<Part<'a>>,
}

impl fmt::Debug for ApiComposer<'_> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let names: Vec<&str> = self.parts.iter().map(|p| p.name.as_str()).collect();
        f.debug_struct("ApiComposer")
            .field("parts", &names)
            .finish()
    }
}

impl<'a> ApiComposer<'a> {
    /// A composer with no parts.
    pub fn new() -> Self {
        Self::default()
    }

    /// Adds a part; `fetch` calls one downstream service. A duplicate name is
    /// an error ([`CompositionError::DuplicatePart`]).
    pub fn add_part<T: 'static>(
        &mut self,
        name: &str,
        required: bool,
        fetch: impl FnOnce() -> CallResult<T> + 'a,
    ) -> Result<&mut Self, CompositionError> {
        if self.parts.iter().any(|p| p.name == name) {
            return Err(CompositionError::DuplicatePart(name.to_string()));
        }
        self.parts.push(Part {
            name: name.to_string(),
            required,
            fetch: Box::new(move || fetch().map(|v| Box::new(v) as Box<dyn Any>)),
        });
        Ok(self)
    }

    /// Calls every part once, in order, then judges the failures.
    pub fn compose(self) -> Result<Composition, CompositionError> {
        let mut composition = Composition::default();
        let mut failed: Vec<(String, bool, String)> = Vec::new();
        for part in self.parts {
            // No early return: a parallel fan-out has already sent every
            // request by the time the first one fails.
            match (part.fetch)() {
                Ok(value) => {
                    composition.values.insert(part.name, value);
                }
                Err(message) => failed.push((part.name, part.required, message)),
            }
        }
        if let Some((part, _, message)) = failed.iter().find(|(_, required, _)| *required) {
            return Err(CompositionError::RequiredPartFailed {
                part: part.clone(),
                message: message.clone(),
            });
        }
        composition.errors = failed
            .into_iter()
            .map(|(part, _, message)| PartFailure { part, message })
            .collect();
        Ok(composition)
    }
}

/// A customer, owned by the user service.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct User {
    /// User id.
    pub id: String,
    /// Display name.
    pub name: String,
}

/// One line of an order. Money is in cents.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OrderLine {
    /// Product sku.
    pub sku: String,
    /// How many.
    pub quantity: u32,
    /// Price of one, in cents.
    pub unit_price_cents: u64,
}

/// An order, owned by the order service.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Order {
    /// Order id.
    pub id: String,
    /// The customer who placed it.
    pub user_id: String,
    /// Its lines.
    pub items: Vec<OrderLine>,
}

/// The user profile service. An `Err` means the call failed.
pub trait UserService {
    /// Fetches one user.
    fn get_user(&self, user_id: &str) -> CallResult<User>;
}

/// The order service.
pub trait OrderService {
    /// Fetches one order.
    fn get_order(&self, order_id: &str) -> CallResult<Order>;
}

/// The recommendation service (nice to have).
pub trait RecommendationService {
    /// Suggests skus for a user.
    fn recommend(&self, user_id: &str) -> CallResult<Vec<String>>;
}

// Closures are services too, which keeps tests and wiring short.
impl<F: Fn(&str) -> CallResult<User>> UserService for F {
    fn get_user(&self, user_id: &str) -> CallResult<User> {
        self(user_id)
    }
}

impl<F: Fn(&str) -> CallResult<Order>> OrderService for F {
    fn get_order(&self, order_id: &str) -> CallResult<Order> {
        self(order_id)
    }
}

impl<F: Fn(&str) -> CallResult<Vec<String>>> RecommendationService for F {
    fn recommend(&self, user_id: &str) -> CallResult<Vec<String>> {
        self(user_id)
    }
}

/// The composed response of the order-details endpoint.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OrderDetails {
    /// The order shown.
    pub order_id: String,
    /// From the user service.
    pub user_name: String,
    /// From the order service.
    pub items: Vec<OrderLine>,
    /// Σ quantity × unit price.
    pub total_cents: u64,
    /// Σ quantity.
    pub item_count: u32,
    /// `None` when that optional part failed; `Some(vec![])` is a success.
    pub recommendations: Option<Vec<String>>,
    /// Names of the optional parts that failed.
    pub errors: Vec<String>,
}

/// The order-details endpoint: user (required) + order (required) +
/// recommendations (optional).
///
/// ```
/// use designpatterns::microservices::apicomposition::*;
/// let composer = OrderDetailsComposer::new(
///     Box::new(|id: &str| -> CallResult<User> { Ok(User { id: id.into(), name: "Ada".into() }) }),
///     Box::new(|id: &str| -> CallResult<Order> {
///         Ok(Order { id: id.into(), user_id: "u-1".into(),
///             items: vec![OrderLine { sku: "book".into(), quantity: 2, unit_price_cents: 1500 }] })
///     }),
///     Box::new(|_: &str| -> CallResult<Vec<String>> { Err("down".into()) }),
/// );
/// let d = composer.get_order_details("u-1", "o-1").unwrap();
/// assert_eq!((d.total_cents, d.recommendations, d.errors), (3000, None, vec!["recommendations".to_string()]));
/// ```
pub struct OrderDetailsComposer {
    users: Box<dyn UserService>,
    orders: Box<dyn OrderService>,
    recommendations: Box<dyn RecommendationService>,
}

impl fmt::Debug for OrderDetailsComposer {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("OrderDetailsComposer")
    }
}

impl OrderDetailsComposer {
    /// Wires the three downstream services.
    pub fn new(
        users: Box<dyn UserService>,
        orders: Box<dyn OrderService>,
        recommendations: Box<dyn RecommendationService>,
    ) -> Self {
        OrderDetailsComposer {
            users,
            orders,
            recommendations,
        }
    }

    /// Composes the details of `order_id` for `user_id`. The three calls are
    /// independent (each needs only the request's ids), which is what makes a
    /// parallel fan-out possible.
    pub fn get_order_details(
        &self,
        user_id: &str,
        order_id: &str,
    ) -> Result<OrderDetails, CompositionError> {
        let mut composer = ApiComposer::new();
        // Distinct constant names, so add_part cannot fail here.
        composer
            .add_part("user", true, || self.users.get_user(user_id))?
            .add_part("order", true, || self.own_order(user_id, order_id))?
            .add_part("recommendations", false, || {
                self.recommendations.recommend(user_id)
            })?;
        let mut c = composer.compose()?;
        let user: User = c.take("user").expect("required part present");
        let order: Order = c.take("order").expect("required part present");
        let total_cents = order
            .items
            .iter()
            .map(|l| u64::from(l.quantity) * l.unit_price_cents)
            .sum();
        let item_count = order.items.iter().map(|l| l.quantity).sum();
        Ok(OrderDetails {
            order_id: order_id.to_string(),
            user_name: user.name,
            items: order.items,
            total_cents,
            item_count,
            recommendations: c.take("recommendations"),
            errors: c.errors.into_iter().map(|f| f.part).collect(),
        })
    }

    /// Fetches the order and checks that it is the user's. Order ids can be
    /// guessed, so being signed in is not enough. The answer is the same as
    /// for an unknown order: it must not confirm that the id exists.
    fn own_order(&self, user_id: &str, order_id: &str) -> CallResult<Order> {
        let order = self.orders.get_order(order_id)?;
        if order.user_id != user_id {
            return Err(format!("no order {order_id}"));
        }
        Ok(order)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;

    fn order(id: &str) -> CallResult<Order> {
        Ok(Order {
            id: id.into(),
            user_id: "u-1".into(),
            items: vec![
                OrderLine {
                    sku: "book".into(),
                    quantity: 2,
                    unit_price_cents: 1500,
                },
                OrderLine {
                    sku: "pen".into(),
                    quantity: 1,
                    unit_price_cents: 250,
                },
            ],
        })
    }

    fn ada(id: &str) -> CallResult<User> {
        Ok(User {
            id: id.into(),
            name: "Ada".into(),
        })
    }

    fn composer(
        users: impl Fn(&str) -> CallResult<User> + 'static,
        orders: impl Fn(&str) -> CallResult<Order> + 'static,
        recs: impl Fn(&str) -> CallResult<Vec<String>> + 'static,
    ) -> OrderDetailsComposer {
        OrderDetailsComposer::new(Box::new(users), Box::new(orders), Box::new(recs))
    }

    #[test]
    fn all_parts_answer() {
        let c = composer(ada, order, |_| Ok(vec!["lamp".into()]));
        let d = c.get_order_details("u-1", "o-1").unwrap();
        assert_eq!(d.user_name, "Ada");
        assert_eq!((d.total_cents, d.item_count), (3250, 3));
        assert_eq!(d.recommendations, Some(vec!["lamp".to_string()]));
        assert!(d.errors.is_empty());
    }

    #[test]
    fn optional_failure_gives_a_partial_response() {
        let c = composer(ada, order, |_| Err("timeout".into()));
        let d = c.get_order_details("u-1", "o-1").unwrap();
        assert_eq!(d.recommendations, None);
        assert_eq!(d.errors, ["recommendations"]);
    }

    #[test]
    fn empty_recommendations_are_a_success() {
        let c = composer(ada, order, |_| Ok(vec![]));
        let d = c.get_order_details("u-1", "o-1").unwrap();
        assert_eq!(d.recommendations, Some(vec![]));
        assert!(d.errors.is_empty());
    }

    #[test]
    fn required_failure_fails_the_request() {
        let c = composer(ada, |_| Err("no such order".into()), |_| Ok(vec![]));
        let err = c.get_order_details("u-1", "o-9").unwrap_err();
        assert_eq!(err.part(), "order");
    }

    #[test]
    fn first_required_failure_in_part_order_is_reported() {
        let c = composer(
            |_| Err("down".into()),
            |_| Err("down".into()),
            |_| Err("down".into()),
        );
        assert_eq!(
            c.get_order_details("u-1", "o-1").unwrap_err().part(),
            "user"
        );
    }

    #[test]
    fn every_part_is_called_once_even_after_a_failure() {
        let calls = RefCell::new(Vec::new());
        let mut composer = ApiComposer::new();
        composer
            .add_part("a", true, || {
                calls.borrow_mut().push("a");
                Err::<u32, _>("x".to_string())
            })
            .unwrap()
            .add_part("b", false, || {
                calls.borrow_mut().push("b");
                Ok(1u32)
            })
            .unwrap();
        assert!(composer.compose().is_err());
        assert_eq!(*calls.borrow(), ["a", "b"]);
    }

    #[test]
    fn duplicate_part_is_an_error() {
        let mut composer = ApiComposer::new();
        composer.add_part("a", true, || Ok(1u8)).unwrap();
        assert_eq!(
            composer.add_part("a", false, || Ok(2u8)).unwrap_err(),
            CompositionError::DuplicatePart("a".into())
        );
    }

    #[test]
    fn take_with_the_wrong_type_is_none() {
        let mut composer = ApiComposer::new();
        composer.add_part("a", true, || Ok(1u8)).unwrap();
        let mut c = composer.compose().unwrap();
        assert!(c.has("a"));
        assert_eq!(c.take::<String>("a"), None);
    }
}
