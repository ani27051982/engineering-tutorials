//! # Facade
//!
//! Placing an order touches three subsystems, each with its own API and
//! failure modes: [`Inventory`], [`Payment`] and [`Shipping`]. The
//! [`OrderFacade`] offers one call, [`OrderFacade::place_order`], that runs
//! them in the right order and undoes earlier steps when a later one fails.
//!
//! The subsystems stay public and usable on their own: a facade simplifies
//! the common path, it does not hide the parts from callers who need them
//! (the saga integration test drives them directly).
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

/// Every way placing an order can fail.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum OrderError {
    /// Quantity was zero.
    InvalidQuantity,
    /// The SKU is not stocked at all.
    UnknownSku(String),
    /// Not enough units on hand.
    OutOfStock {
        /// The SKU asked for.
        sku: String,
        /// Units requested.
        requested: u32,
        /// Units available.
        available: u32,
    },
    /// The customer's balance does not cover the charge.
    PaymentDeclined {
        /// Customer that was charged.
        customer: String,
        /// Amount that was refused, in cents.
        amount_cents: u64,
    },
    /// The shipping address is empty.
    InvalidAddress,
    /// A refund named a payment that does not exist (or was already refunded).
    UnknownPayment(u64),
}

impl fmt::Display for OrderError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            OrderError::InvalidQuantity => write!(f, "quantity must be at least 1"),
            OrderError::UnknownSku(s) => write!(f, "unknown sku {s}"),
            OrderError::OutOfStock {
                sku,
                requested,
                available,
            } => write!(
                f,
                "out of stock: {sku} requested {requested}, available {available}"
            ),
            OrderError::PaymentDeclined {
                customer,
                amount_cents,
            } => write!(f, "payment of {amount_cents} cents declined for {customer}"),
            OrderError::InvalidAddress => write!(f, "shipping address is empty"),
            OrderError::UnknownPayment(id) => write!(f, "unknown payment {id}"),
        }
    }
}

impl std::error::Error for OrderError {}

/// Stock levels per SKU.
#[derive(Debug, Clone, Default)]
pub struct Inventory {
    stock: BTreeMap<String, u32>,
}

impl Inventory {
    /// An empty warehouse.
    pub fn new() -> Self {
        Self::default()
    }

    /// Adds `qty` units of `sku`.
    pub fn restock(&mut self, sku: &str, qty: u32) {
        *self.stock.entry(sku.to_string()).or_insert(0) += qty;
    }

    /// Units of `sku` on hand (0 if unknown).
    pub fn available(&self, sku: &str) -> u32 {
        self.stock.get(sku).copied().unwrap_or(0)
    }

    /// Takes `qty` units out of stock.
    ///
    /// # Errors
    /// [`OrderError::UnknownSku`] or [`OrderError::OutOfStock`]; stock is unchanged on error.
    pub fn reserve(&mut self, sku: &str, qty: u32) -> Result<(), OrderError> {
        let on_hand = self
            .stock
            .get_mut(sku)
            .ok_or_else(|| OrderError::UnknownSku(sku.to_string()))?;
        if *on_hand < qty {
            return Err(OrderError::OutOfStock {
                sku: sku.to_string(),
                requested: qty,
                available: *on_hand,
            });
        }
        *on_hand -= qty;
        Ok(())
    }

    /// Puts `qty` units back (the compensation for [`Inventory::reserve`]).
    pub fn release(&mut self, sku: &str, qty: u32) {
        self.restock(sku, qty);
    }
}

/// A toy payment provider backed by customer balances.
#[derive(Debug, Clone, Default)]
pub struct Payment {
    balances: BTreeMap<String, u64>,
    // payment id -> (customer, amount); removed on refund so refunds are not doubled.
    captured: BTreeMap<u64, (String, u64)>,
    next_id: u64,
}

impl Payment {
    /// A provider with no customers.
    pub fn new() -> Self {
        Self::default()
    }

    /// Sets a customer's available balance in cents.
    pub fn set_balance(&mut self, customer: &str, cents: u64) {
        self.balances.insert(customer.to_string(), cents);
    }

    /// A customer's current balance (0 if unknown).
    pub fn balance(&self, customer: &str) -> u64 {
        self.balances.get(customer).copied().unwrap_or(0)
    }

    /// Charges `amount_cents` and returns a payment id.
    ///
    /// # Errors
    /// [`OrderError::PaymentDeclined`] if the balance is too low; nothing is charged.
    pub fn charge(&mut self, customer: &str, amount_cents: u64) -> Result<u64, OrderError> {
        let balance = self.balances.entry(customer.to_string()).or_insert(0);
        if *balance < amount_cents {
            return Err(OrderError::PaymentDeclined {
                customer: customer.to_string(),
                amount_cents,
            });
        }
        *balance -= amount_cents;
        self.next_id += 1;
        self.captured
            .insert(self.next_id, (customer.to_string(), amount_cents));
        Ok(self.next_id)
    }

    /// Gives the money for `payment_id` back (compensation for [`Payment::charge`]).
    ///
    /// # Errors
    /// [`OrderError::UnknownPayment`] if the id is unknown or already refunded.
    pub fn refund(&mut self, payment_id: u64) -> Result<(), OrderError> {
        let (customer, amount) = self
            .captured
            .remove(&payment_id)
            .ok_or(OrderError::UnknownPayment(payment_id))?;
        *self.balances.entry(customer).or_insert(0) += amount;
        Ok(())
    }
}

/// Creates shipments and hands out tracking numbers.
#[derive(Debug, Clone, Default)]
pub struct Shipping {
    shipments: Vec<(String, String)>,
}

impl Shipping {
    /// A carrier with no shipments yet.
    pub fn new() -> Self {
        Self::default()
    }

    /// Books a shipment and returns its tracking number (`TRK-0001`, ...).
    ///
    /// # Errors
    /// [`OrderError::InvalidAddress`] if `address` is blank.
    pub fn ship(&mut self, order_id: &str, address: &str) -> Result<String, OrderError> {
        if address.trim().is_empty() {
            return Err(OrderError::InvalidAddress);
        }
        let tracking = format!("TRK-{:04}", self.shipments.len() + 1);
        self.shipments
            .push((order_id.to_string(), address.to_string()));
        Ok(tracking)
    }

    /// Number of shipments booked so far.
    pub fn shipment_count(&self) -> usize {
        self.shipments.len()
    }
}

/// What a successful order returns.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OrderReceipt {
    /// Order id assigned by the facade (`ORD-1`, ...).
    pub order_id: String,
    /// Amount charged, in cents.
    pub total_cents: u64,
    /// Id from the payment provider.
    pub payment_id: u64,
    /// Tracking number from the carrier.
    pub tracking_number: String,
}

/// One simple entry point over the three subsystems.
///
/// ```
/// use designpatterns::structural::facade::*;
/// let mut shop = OrderFacade::new(Inventory::new(), Payment::new(), Shipping::new());
/// shop.inventory_mut().restock("BOOK", 5);
/// shop.payment_mut().set_balance("ann", 10_000);
/// let receipt = shop.place_order("ann", "BOOK", 2, 1_500, "1 Main St").unwrap();
/// assert_eq!(receipt.total_cents, 3_000);
/// assert_eq!(shop.inventory().available("BOOK"), 3);
/// ```
#[derive(Debug, Clone)]
pub struct OrderFacade {
    inventory: Inventory,
    payment: Payment,
    shipping: Shipping,
    orders_placed: u64,
}

impl OrderFacade {
    /// Builds the facade around existing subsystems.
    pub fn new(inventory: Inventory, payment: Payment, shipping: Shipping) -> Self {
        OrderFacade {
            inventory,
            payment,
            shipping,
            orders_placed: 0,
        }
    }

    /// Reserves stock, charges the customer and books shipping.
    ///
    /// Either all three happen or none do: a failed payment releases the
    /// stock, a failed shipment refunds the payment and releases the stock.
    /// That clean-up logic is exactly what callers no longer have to repeat.
    ///
    /// # Errors
    /// Any [`OrderError`] from validation or from a subsystem.
    pub fn place_order(
        &mut self,
        customer: &str,
        sku: &str,
        quantity: u32,
        unit_price_cents: u64,
        address: &str,
    ) -> Result<OrderReceipt, OrderError> {
        if quantity == 0 {
            return Err(OrderError::InvalidQuantity);
        }
        // Saturating, not `*`: a release build would wrap 2^64 cents around to 0 and
        // sell the goods for nothing. A saturated total is declined instead.
        let total_cents = unit_price_cents.saturating_mul(u64::from(quantity));
        let order_id = format!("ORD-{}", self.orders_placed + 1);

        self.inventory.reserve(sku, quantity)?;

        let payment_id = match self.payment.charge(customer, total_cents) {
            Ok(id) => id,
            Err(e) => {
                self.inventory.release(sku, quantity);
                return Err(e);
            }
        };

        let tracking_number = match self.shipping.ship(&order_id, address) {
            Ok(t) => t,
            Err(e) => {
                // The id came from `charge` a moment ago, so the refund cannot miss.
                let _ = self.payment.refund(payment_id);
                self.inventory.release(sku, quantity);
                return Err(e);
            }
        };

        self.orders_placed += 1;
        Ok(OrderReceipt {
            order_id,
            total_cents,
            payment_id,
            tracking_number,
        })
    }

    /// Read access to the inventory subsystem.
    pub fn inventory(&self) -> &Inventory {
        &self.inventory
    }

    /// Write access to the inventory subsystem (e.g. to restock).
    pub fn inventory_mut(&mut self) -> &mut Inventory {
        &mut self.inventory
    }

    /// Read access to the payment subsystem.
    pub fn payment(&self) -> &Payment {
        &self.payment
    }

    /// Write access to the payment subsystem (e.g. to set balances).
    pub fn payment_mut(&mut self) -> &mut Payment {
        &mut self.payment
    }

    /// Read access to the shipping subsystem.
    pub fn shipping(&self) -> &Shipping {
        &self.shipping
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn shop() -> OrderFacade {
        let mut inventory = Inventory::new();
        inventory.restock("MUG", 10);
        let mut payment = Payment::new();
        payment.set_balance("ann", 5_000);
        OrderFacade::new(inventory, payment, Shipping::new())
    }

    #[test]
    fn a_total_that_does_not_fit_is_declined_not_undercharged() {
        let mut f = shop();
        // u64::MAX / 2 + 1 cents, twice: exactly 2^64, which wraps to 0.
        let err = f
            .place_order("ann", "MUG", 2, u64::MAX / 2 + 1, "1 Main St")
            .unwrap_err();
        assert!(matches!(err, OrderError::PaymentDeclined { .. }));
        assert_eq!(f.inventory().available("MUG"), 10);
    }

    #[test]
    fn happy_path_touches_all_subsystems() {
        let mut shop = shop();
        let receipt = shop
            .place_order("ann", "MUG", 3, 1_000, "1 Main St")
            .unwrap();
        assert_eq!(
            receipt,
            OrderReceipt {
                order_id: "ORD-1".into(),
                total_cents: 3_000,
                payment_id: 1,
                tracking_number: "TRK-0001".into(),
            }
        );
        assert_eq!(shop.inventory().available("MUG"), 7);
        assert_eq!(shop.payment().balance("ann"), 2_000);
        assert_eq!(shop.shipping().shipment_count(), 1);
    }

    #[test]
    fn declined_payment_releases_stock() {
        let mut shop = shop();
        let err = shop
            .place_order("ann", "MUG", 6, 1_000, "1 Main St")
            .unwrap_err();
        assert!(matches!(
            err,
            OrderError::PaymentDeclined {
                amount_cents: 6_000,
                ..
            }
        ));
        assert_eq!(shop.inventory().available("MUG"), 10);
        assert_eq!(shop.payment().balance("ann"), 5_000);
    }

    #[test]
    fn failed_shipping_refunds_and_releases() {
        let mut shop = shop();
        let err = shop.place_order("ann", "MUG", 1, 1_000, "  ").unwrap_err();
        assert_eq!(err, OrderError::InvalidAddress);
        assert_eq!(shop.inventory().available("MUG"), 10);
        assert_eq!(shop.payment().balance("ann"), 5_000);
        assert_eq!(shop.shipping().shipment_count(), 0);
    }

    #[test]
    fn stock_errors_come_first() {
        let mut shop = shop();
        assert_eq!(
            shop.place_order("ann", "HAT", 1, 1, "x").unwrap_err(),
            OrderError::UnknownSku("HAT".into())
        );
        assert!(matches!(
            shop.place_order("ann", "MUG", 11, 1, "x").unwrap_err(),
            OrderError::OutOfStock { available: 10, .. }
        ));
        assert_eq!(
            shop.place_order("ann", "MUG", 0, 1, "x").unwrap_err(),
            OrderError::InvalidQuantity
        );
    }

    #[test]
    fn refund_twice_is_an_error() {
        let mut payment = Payment::new();
        payment.set_balance("bo", 100);
        let id = payment.charge("bo", 60).unwrap();
        payment.refund(id).unwrap();
        assert_eq!(payment.refund(id), Err(OrderError::UnknownPayment(id)));
        assert_eq!(payment.balance("bo"), 100);
    }

    #[test]
    fn order_ids_count_only_successful_orders() {
        let mut shop = shop();
        let _ = shop.place_order("ann", "MUG", 100, 1, "x");
        let receipt = shop.place_order("ann", "MUG", 1, 1, "x").unwrap();
        assert_eq!(receipt.order_id, "ORD-1");
    }
}
