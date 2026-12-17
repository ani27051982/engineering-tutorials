//! # Database per Service
//!
//! Each service owns its data and hides it behind an API. The order service
//! must know whether a customer can afford an order. With one shared database
//! it would simply read the customers table. Here it cannot: [`CustomerService`]
//! keeps its rows in a private field, and the only way in is its public
//! methods ([`CustomerService::reserve_credit`], [`CustomerService::release_credit`],
//! [`CustomerService::available_credit`]).
//!
//! Why bother? Whoever reads a table depends on its schema and has to copy the
//! rules that keep it consistent. [`SharedDatabaseOrderService`] at the bottom
//! shows such a copied rule going wrong.
//!
//! `CustomerService` is a cheap handle: clones share the same private store,
//! the way several clients talk to one running service. Everything runs in
//! one thread here; in production each service is its own deployable with its
//! own database and the calls cross the network.
//!
//! ```
//! use designpatterns::microservices::databaseperservice::*;
//! let customers = CustomerService::new();
//! customers.register_customer("c1", 10_000).unwrap();
//! let mut orders = OrderService::new(customers.clone());
//! orders.place_order("o1", "c1", 6_000).unwrap();
//! assert!(matches!(orders.place_order("o2", "c1", 6_000), Err(ServiceError::CreditLimitExceeded { .. })));
//! orders.cancel_order("o1").unwrap();
//! assert_eq!(customers.available_credit("c1"), Ok(10_000));
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::collections::BTreeMap;
use std::fmt;
use std::rc::Rc;

/// Errors of both services.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ServiceError {
    /// The customer service has no customer with that id.
    UnknownCustomer(String),
    /// A reservation would take the customer over their credit limit.
    CreditLimitExceeded {
        /// Customer id.
        customer_id: String,
        /// Amount asked for.
        requested: i64,
        /// Credit still free.
        available: i64,
    },
    /// The order service has no order with that id.
    UnknownOrder(String),
    /// Bad input: a non-positive amount, a negative limit or a reused id.
    InvalidArgument(String),
    /// The operation is not allowed in the order's current status.
    InvalidState(String),
}

impl fmt::Display for ServiceError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            ServiceError::UnknownCustomer(id) => write!(f, "unknown customer {id}"),
            ServiceError::CreditLimitExceeded {
                customer_id,
                requested,
                available,
            } => {
                write!(
                    f,
                    "customer {customer_id}: {requested} requested, {available} available"
                )
            }
            ServiceError::UnknownOrder(id) => write!(f, "unknown order {id}"),
            ServiceError::InvalidArgument(why) | ServiceError::InvalidState(why) => {
                f.write_str(why)
            }
        }
    }
}

impl std::error::Error for ServiceError {}

/// Life cycle of an order.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum OrderStatus {
    /// Credit is reserved.
    Placed,
    /// Credit was released.
    Cancelled,
}

impl OrderStatus {
    /// `"PLACED"` or `"CANCELLED"`, as in the fixtures.
    pub fn as_str(self) -> &'static str {
        match self {
            OrderStatus::Placed => "PLACED",
            OrderStatus::Cancelled => "CANCELLED",
        }
    }
}

/// An order as the order service stores it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Order {
    /// Order id.
    pub order_id: String,
    /// Who placed it.
    pub customer_id: String,
    /// Amount in cents.
    pub amount_cents: i64,
    /// Current status.
    pub status: OrderStatus,
}

/// A row of the customer service's private table. Never leaves the module.
#[derive(Debug)]
struct CustomerRow {
    credit_limit_cents: i64,
    // order id -> reserved amount. Keyed by order so a reservation can be
    // released exactly once, whoever retries the call.
    reservations: BTreeMap<String, i64>,
}

impl CustomerRow {
    fn available(&self) -> i64 {
        self.credit_limit_cents - self.reservations.values().sum::<i64>()
    }
}

/// Owns customers and their credit. Other services use only the methods
/// below. Clones are handles to the same service.
#[derive(Debug, Clone, Default)]
pub struct CustomerService {
    // The customer service's database. Private: no other module can reach it.
    customers: Rc<RefCell<BTreeMap<String, CustomerRow>>>,
}

impl CustomerService {
    /// A service with an empty private store.
    pub fn new() -> Self {
        Self::default()
    }

    /// Adds a customer with a credit limit (0 is allowed).
    ///
    /// # Errors
    /// [`ServiceError::InvalidArgument`] if the id is taken or the limit is negative.
    pub fn register_customer(
        &self,
        customer_id: &str,
        credit_limit_cents: i64,
    ) -> Result<(), ServiceError> {
        let mut customers = self.customers.borrow_mut();
        if customers.contains_key(customer_id) {
            return Err(ServiceError::InvalidArgument(format!(
                "customer {customer_id} already exists"
            )));
        }
        if credit_limit_cents < 0 {
            return Err(ServiceError::InvalidArgument(
                "credit limit must not be negative".into(),
            ));
        }
        customers.insert(
            customer_id.to_string(),
            CustomerRow {
                credit_limit_cents,
                reservations: BTreeMap::new(),
            },
        );
        Ok(())
    }

    /// Credit limit minus everything currently reserved.
    ///
    /// # Errors
    /// [`ServiceError::UnknownCustomer`].
    pub fn available_credit(&self, customer_id: &str) -> Result<i64, ServiceError> {
        self.with_row(customer_id, |row| Ok(row.available()))
    }

    /// Reserves `amount_cents` of the customer's credit for `order_id`.
    /// Reserving exactly the available credit is allowed.
    ///
    /// # Errors
    /// [`ServiceError::UnknownCustomer`]; [`ServiceError::InvalidArgument`] if the
    /// amount is not positive or the order already holds a reservation;
    /// [`ServiceError::CreditLimitExceeded`] if the amount is more than is available.
    pub fn reserve_credit(
        &self,
        customer_id: &str,
        order_id: &str,
        amount_cents: i64,
    ) -> Result<(), ServiceError> {
        self.with_row(customer_id, |row| {
            if amount_cents <= 0 {
                return Err(ServiceError::InvalidArgument(
                    "amount must be positive".into(),
                ));
            }
            if row.reservations.contains_key(order_id) {
                return Err(ServiceError::InvalidArgument(format!(
                    "order {order_id} already holds a reservation"
                )));
            }
            let available = row.available();
            if amount_cents > available {
                return Err(ServiceError::CreditLimitExceeded {
                    customer_id: customer_id.to_string(),
                    requested: amount_cents,
                    available,
                });
            }
            row.reservations.insert(order_id.to_string(), amount_cents);
            Ok(())
        })
    }

    /// Releases the reservation held by `order_id` and returns whether there
    /// was one. Idempotent on purpose: a caller that retries after a timeout
    /// must not release credit twice.
    ///
    /// # Errors
    /// [`ServiceError::UnknownCustomer`].
    pub fn release_credit(&self, customer_id: &str, order_id: &str) -> Result<bool, ServiceError> {
        self.with_row(customer_id, |row| {
            Ok(row.reservations.remove(order_id).is_some())
        })
    }

    fn with_row<T>(
        &self,
        customer_id: &str,
        f: impl FnOnce(&mut CustomerRow) -> Result<T, ServiceError>,
    ) -> Result<T, ServiceError> {
        let mut customers = self.customers.borrow_mut();
        let row = customers
            .get_mut(customer_id)
            .ok_or_else(|| ServiceError::UnknownCustomer(customer_id.to_string()))?;
        f(row)
    }
}

/// Owns orders. Asks the customer service for credit through its public API.
#[derive(Debug)]
pub struct OrderService {
    customers: CustomerService,
    orders: BTreeMap<String, Order>, // the order service's own private store
}

impl OrderService {
    /// An order service; `customers` is the only way to reach customer data.
    pub fn new(customers: CustomerService) -> Self {
        OrderService {
            customers,
            orders: BTreeMap::new(),
        }
    }

    /// Reserves credit for the order and stores it as [`OrderStatus::Placed`].
    ///
    /// # Errors
    /// [`ServiceError::InvalidArgument`] if the amount is not positive or the
    /// order id is already used; otherwise the customer service's error. On
    /// any error nothing is stored.
    pub fn place_order(
        &mut self,
        order_id: &str,
        customer_id: &str,
        amount_cents: i64,
    ) -> Result<Order, ServiceError> {
        if amount_cents <= 0 {
            return Err(ServiceError::InvalidArgument(
                "amount must be positive".into(),
            ));
        }
        if self.orders.contains_key(order_id) {
            return Err(ServiceError::InvalidArgument(format!(
                "order {order_id} already exists"
            )));
        }
        // The credit rule lives in the customer service; we only ask. If this
        // fails, nothing has been written on our side.
        self.customers
            .reserve_credit(customer_id, order_id, amount_cents)?;
        let order = Order {
            order_id: order_id.to_string(),
            customer_id: customer_id.to_string(),
            amount_cents,
            status: OrderStatus::Placed,
        };
        self.orders.insert(order_id.to_string(), order.clone());
        Ok(order)
    }

    /// Releases the order's credit and marks it [`OrderStatus::Cancelled`].
    ///
    /// # Errors
    /// [`ServiceError::UnknownOrder`]; [`ServiceError::InvalidState`] if the
    /// order is not placed.
    pub fn cancel_order(&mut self, order_id: &str) -> Result<(), ServiceError> {
        let order = self
            .orders
            .get_mut(order_id)
            .ok_or_else(|| ServiceError::UnknownOrder(order_id.to_string()))?;
        if order.status != OrderStatus::Placed {
            return Err(ServiceError::InvalidState(format!(
                "order {order_id} is {}",
                order.status.as_str()
            )));
        }
        self.customers
            .release_credit(&order.customer_id, order_id)?;
        order.status = OrderStatus::Cancelled;
        Ok(())
    }

    /// Status of an order.
    ///
    /// # Errors
    /// [`ServiceError::UnknownOrder`].
    pub fn order_status(&self, order_id: &str) -> Result<OrderStatus, ServiceError> {
        self.orders
            .get(order_id)
            .map(|o| o.status)
            .ok_or_else(|| ServiceError::UnknownOrder(order_id.to_string()))
    }

    /// The order, if it exists.
    pub fn get_order(&self, order_id: &str) -> Option<&Order> {
        self.orders.get(order_id)
    }
}

// ---------------------------------------------------------------------------
// Anti-pattern, kept for comparison: two services sharing one database.
// ---------------------------------------------------------------------------

/// A customer row in the shared database, readable and writable by anyone.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SharedCustomerRow {
    /// The limit.
    pub credit_limit_cents: i64,
    /// Everything reserved so far, maintained by whoever writes the row.
    pub reserved_cents: i64,
}

/// One store for every service: the thing Database per Service avoids. Its
/// tables are public on purpose.
#[derive(Debug, Default)]
pub struct SharedDatabase {
    /// The customers table.
    pub customers: BTreeMap<String, SharedCustomerRow>,
    /// Order id -> amount.
    pub orders: BTreeMap<String, i64>,
}

impl SharedDatabase {
    /// Empty public tables.
    pub fn new() -> Self {
        Self::default()
    }

    /// Whether more credit is reserved than the limit allows (a broken invariant).
    pub fn over_committed(&self, customer_id: &str) -> bool {
        let row = &self.customers[customer_id];
        row.reserved_cents > row.credit_limit_cents
    }
}

/// DO NOT COPY: an order service that reads the customer table directly. It
/// re-implements the credit rule from memory as "amount <= limit" and forgets
/// reservations that already exist, so two orders that each fit the limit
/// are both accepted.
#[derive(Debug, Default)]
pub struct SharedDatabaseOrderService;

impl SharedDatabaseOrderService {
    /// Places an order by reading and writing the customer row of `db` directly.
    ///
    /// # Errors
    /// [`ServiceError::CreditLimitExceeded`] only if this single order exceeds the limit.
    pub fn place_order(
        &self,
        db: &mut SharedDatabase,
        order_id: &str,
        customer_id: &str,
        amount_cents: i64,
    ) -> Result<(), ServiceError> {
        let row = db
            .customers
            .get_mut(customer_id)
            .expect("the anti-pattern trusts its own reads");
        if amount_cents > row.credit_limit_cents {
            // the copied, outdated rule
            return Err(ServiceError::CreditLimitExceeded {
                customer_id: customer_id.to_string(),
                requested: amount_cents,
                available: row.credit_limit_cents,
            });
        }
        row.reserved_cents += amount_cents; // a second writer to the customer's column
        db.orders.insert(order_id.to_string(), amount_cents);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn setup(limit: i64) -> (CustomerService, OrderService) {
        let customers = CustomerService::new();
        customers.register_customer("c1", limit).unwrap();
        let orders = OrderService::new(customers.clone());
        (customers, orders)
    }

    #[test]
    fn place_order_reserves_credit_through_the_customer_api() {
        let (customers, mut orders) = setup(10_000);
        let order = orders.place_order("o1", "c1", 6_000).unwrap();
        assert_eq!(order.status, OrderStatus::Placed);
        assert_eq!(customers.available_credit("c1"), Ok(4_000));
        assert_eq!(orders.order_status("o1"), Ok(OrderStatus::Placed));
    }

    #[test]
    fn reserving_exactly_the_available_credit_is_allowed() {
        let (customers, mut orders) = setup(5_000);
        orders.place_order("o1", "c1", 5_000).unwrap();
        assert_eq!(customers.available_credit("c1"), Ok(0));
    }

    #[test]
    fn credit_exceeded_stores_nothing() {
        let (customers, mut orders) = setup(5_000);
        let err = orders.place_order("o1", "c1", 5_001).unwrap_err();
        assert!(matches!(
            err,
            ServiceError::CreditLimitExceeded {
                requested: 5_001,
                available: 5_000,
                ..
            }
        ));
        assert!(orders.get_order("o1").is_none());
        assert_eq!(customers.available_credit("c1"), Ok(5_000));
    }

    #[test]
    fn unknown_customer_is_rejected_everywhere() {
        let (customers, mut orders) = setup(100);
        let unknown = Err(ServiceError::UnknownCustomer("ghost".into()));
        assert_eq!(orders.place_order("o1", "ghost", 1).map(|_| ()), unknown);
        assert_eq!(customers.available_credit("ghost").map(|_| ()), unknown);
        assert_eq!(customers.release_credit("ghost", "o1").map(|_| ()), unknown);
        assert!(orders.get_order("o1").is_none());
    }

    #[test]
    fn cancel_releases_credit_and_cannot_repeat() {
        let (customers, mut orders) = setup(10_000);
        orders.place_order("o1", "c1", 3_000).unwrap();
        orders.cancel_order("o1").unwrap();
        assert_eq!(orders.order_status("o1"), Ok(OrderStatus::Cancelled));
        assert_eq!(customers.available_credit("c1"), Ok(10_000));
        assert!(matches!(
            orders.cancel_order("o1"),
            Err(ServiceError::InvalidState(_))
        ));
        assert_eq!(
            orders.cancel_order("o9"),
            Err(ServiceError::UnknownOrder("o9".into()))
        );
        assert_eq!(
            orders.order_status("o9"),
            Err(ServiceError::UnknownOrder("o9".into()))
        );
    }

    #[test]
    fn invalid_arguments_are_rejected() {
        let (customers, mut orders) = setup(1_000);
        for amount in [0, -1] {
            assert!(matches!(
                orders.place_order("o1", "c1", amount),
                Err(ServiceError::InvalidArgument(_))
            ));
            assert!(matches!(
                customers.reserve_credit("c1", "r1", amount),
                Err(ServiceError::InvalidArgument(_))
            ));
        }
        orders.place_order("o1", "c1", 100).unwrap();
        orders.cancel_order("o1").unwrap();
        assert!(matches!(
            orders.place_order("o1", "c1", 100),
            Err(ServiceError::InvalidArgument(_))
        ));
        assert!(matches!(
            customers.register_customer("c1", 5),
            Err(ServiceError::InvalidArgument(_))
        ));
        assert!(matches!(
            customers.register_customer("c2", -1),
            Err(ServiceError::InvalidArgument(_))
        ));
        customers.register_customer("c3", 0).unwrap();
    }

    #[test]
    fn release_is_idempotent_and_frees_the_reservation_id() {
        let (customers, _) = setup(1_000);
        customers.reserve_credit("c1", "r1", 100).unwrap();
        assert!(matches!(
            customers.reserve_credit("c1", "r1", 100),
            Err(ServiceError::InvalidArgument(_))
        ));
        assert_eq!(customers.release_credit("c1", "r1"), Ok(true));
        assert_eq!(customers.release_credit("c1", "r1"), Ok(false));
        customers.reserve_credit("c1", "r1", 100).unwrap();
        assert_eq!(customers.available_credit("c1"), Ok(900));
    }

    #[test]
    fn shared_database_lets_the_order_service_over_commit() {
        let mut db = SharedDatabase::new();
        db.customers.insert(
            "c1".into(),
            SharedCustomerRow {
                credit_limit_cents: 10_000,
                reserved_cents: 0,
            },
        );
        let orders = SharedDatabaseOrderService;
        orders.place_order(&mut db, "o1", "c1", 6_000).unwrap();
        orders.place_order(&mut db, "o2", "c1", 6_000).unwrap();
        assert!(db.over_committed("c1"));
        assert!(orders.place_order(&mut db, "o3", "c1", 10_001).is_err());
    }
}
