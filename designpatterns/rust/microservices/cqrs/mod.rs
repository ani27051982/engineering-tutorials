//! # CQRS (Command Query Responsibility Segregation)
//!
//! A product catalogue with separate write and read models. Writes and reads
//! have different needs: the write side must enforce rules ("price must be
//! positive", "stock cannot go below zero"); the read side wants a list that
//! is cheap to show ("all kitchen products with price and an in-stock flag").
//!
//! * [`CatalogWriteModel`] validates commands against its own state and
//!   records what happened as [`CatalogEvent`]s in an append-only log.
//! * [`ProductListView`] is a denormalised read model, changed only by
//!   [`CatalogProjector`], which applies the events it has not seen yet.
//!
//! The read side is eventually consistent: after a command the view shows the
//! old data until [`CatalogProjector::project`] runs. The step is explicit so
//! tests can observe the stale read; in production a worker runs it
//! continuously.
//!
//! ```
//! use designpatterns::microservices::cqrs::*;
//! let mut catalog = CatalogWriteModel::new();
//! let mut view = ProductListView::new();
//! catalog.create_product("p1", "Mug", "kitchen", 1200).unwrap();
//! assert!(view.list_category("kitchen").is_empty()); // stale until projected
//! CatalogProjector.project(&catalog, &mut view);
//! assert_eq!(view.list_category("kitchen")[0].price_cents, 1200);
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

/// The write model refused a command; no event was recorded.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CommandRejected(pub String);

impl fmt::Display for CommandRejected {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "command rejected: {}", self.0)
    }
}

impl std::error::Error for CommandRejected {}

fn rejected<T>(why: impl Into<String>) -> Result<T, CommandRejected> {
    Err(CommandRejected(why.into()))
}

/// An event recorded by the write model. `position` is 1-based in append order.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CatalogEvent {
    /// A product was added (stock starts at 0).
    ProductCreated {
        /// Log position.
        position: u64,
        /// Product id.
        sku: String,
        /// Display name.
        name: String,
        /// Category for the list view.
        category: String,
        /// Price in cents.
        price_cents: i64,
    },
    /// A product's price was set.
    PriceChanged {
        /// Log position.
        position: u64,
        /// Product id.
        sku: String,
        /// New price in cents.
        price_cents: i64,
    },
    /// Stock changed by `delta`; `quantity` is the level afterwards.
    StockAdjusted {
        /// Log position.
        position: u64,
        /// Product id.
        sku: String,
        /// Change.
        delta: i64,
        /// Level after the change.
        quantity: i64,
    },
}

impl CatalogEvent {
    /// The event's log position.
    pub fn position(&self) -> u64 {
        match self {
            CatalogEvent::ProductCreated { position, .. }
            | CatalogEvent::PriceChanged { position, .. }
            | CatalogEvent::StockAdjusted { position, .. } => *position,
        }
    }
}

/// Write-side state: only what validation needs.
#[derive(Debug)]
struct Product {
    price_cents: i64,
    stock: i64,
}

/// Validates commands and appends the resulting events.
#[derive(Debug, Default)]
pub struct CatalogWriteModel {
    products: BTreeMap<String, Product>,
    events: Vec<CatalogEvent>, // position n is index n - 1
}

impl CatalogWriteModel {
    /// A write model with no products.
    pub fn new() -> Self {
        Self::default()
    }

    fn next_position(&self) -> u64 {
        self.events.len() as u64 + 1
    }

    /// Adds a product with stock 0.
    ///
    /// # Errors
    /// [`CommandRejected`] for an empty sku, name or category, a price <= 0 or a known sku.
    pub fn create_product(
        &mut self,
        sku: &str,
        name: &str,
        category: &str,
        price_cents: i64,
    ) -> Result<(), CommandRejected> {
        if sku.is_empty() || name.is_empty() || category.is_empty() {
            return rejected("sku, name and category are required");
        }
        if price_cents <= 0 {
            return rejected("price must be positive");
        }
        if self.products.contains_key(sku) {
            return rejected(format!("product {sku} already exists"));
        }
        self.products.insert(
            sku.to_string(),
            Product {
                price_cents,
                stock: 0,
            },
        );
        let position = self.next_position();
        self.events.push(CatalogEvent::ProductCreated {
            position,
            sku: sku.to_string(),
            name: name.to_string(),
            category: category.to_string(),
            price_cents,
        });
        Ok(())
    }

    /// Sets a new price (the same price is accepted and recorded).
    ///
    /// # Errors
    /// [`CommandRejected`] for an unknown sku or a price <= 0.
    pub fn change_price(&mut self, sku: &str, price_cents: i64) -> Result<(), CommandRejected> {
        let position = self.next_position();
        let Some(product) = self.products.get_mut(sku) else {
            return rejected(format!("unknown product {sku}"));
        };
        if price_cents <= 0 {
            return rejected("price must be positive");
        }
        product.price_cents = price_cents;
        self.events.push(CatalogEvent::PriceChanged {
            position,
            sku: sku.to_string(),
            price_cents,
        });
        Ok(())
    }

    /// Adds (positive) or removes (negative) stock.
    ///
    /// # Errors
    /// [`CommandRejected`] for an unknown sku, a zero delta or stock going below 0.
    pub fn adjust_stock(&mut self, sku: &str, delta: i64) -> Result<(), CommandRejected> {
        let position = self.next_position();
        let Some(product) = self.products.get_mut(sku) else {
            return rejected(format!("unknown product {sku}"));
        };
        if delta == 0 {
            return rejected("delta must not be 0");
        }
        if product.stock + delta < 0 {
            return rejected(format!("only {} of {sku} in stock", product.stock));
        }
        product.stock += delta;
        let quantity = product.stock;
        self.events.push(CatalogEvent::StockAdjusted {
            position,
            sku: sku.to_string(),
            delta,
            quantity,
        });
        Ok(())
    }

    /// Events with a position greater than `position`, oldest first.
    pub fn events_after(&self, position: u64) -> &[CatalogEvent] {
        let start = usize::try_from(position)
            .unwrap_or(usize::MAX)
            .min(self.events.len());
        &self.events[start..]
    }

    /// Position of the newest event (0 when there is none).
    pub fn last_position(&self) -> u64 {
        self.events.len() as u64
    }
}

/// One line of the product list, ready to display.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ProductRow {
    /// Product id.
    pub sku: String,
    /// Display name.
    pub name: String,
    /// Current price in cents.
    pub price_cents: i64,
    /// Whether the stock is above zero.
    pub in_stock: bool,
}

/// The read model: rows grouped by category, updated only by events.
#[derive(Debug, Default)]
pub struct ProductListView {
    // category -> sku -> row: shaped for the query, not for the rules.
    // BTreeMaps keep both levels sorted, which is the order the queries need.
    by_category: BTreeMap<String, BTreeMap<String, ProductRow>>,
    category_of: BTreeMap<String, String>,
    checkpoint: u64,
}

impl ProductListView {
    /// An empty view that has applied no event.
    pub fn new() -> Self {
        Self::default()
    }

    /// Folds one event into the view and moves the checkpoint to its position.
    pub fn apply(&mut self, event: &CatalogEvent) {
        match event {
            CatalogEvent::ProductCreated {
                sku,
                name,
                category,
                price_cents,
                ..
            } => {
                self.category_of.insert(sku.clone(), category.clone());
                self.by_category
                    .entry(category.clone())
                    .or_default()
                    .insert(
                        sku.clone(),
                        ProductRow {
                            sku: sku.clone(),
                            name: name.clone(),
                            price_cents: *price_cents,
                            in_stock: false,
                        },
                    );
            }
            CatalogEvent::PriceChanged {
                sku, price_cents, ..
            } => {
                if let Some(row) = self.row_mut(sku) {
                    row.price_cents = *price_cents;
                }
            }
            CatalogEvent::StockAdjusted { sku, quantity, .. } => {
                // The event carries the resulting level, so the view needs no stock arithmetic.
                if let Some(row) = self.row_mut(sku) {
                    row.in_stock = *quantity > 0;
                }
            }
        }
        self.checkpoint = event.position();
    }

    fn row_mut(&mut self, sku: &str) -> Option<&mut ProductRow> {
        let category = self.category_of.get(sku)?;
        self.by_category.get_mut(category)?.get_mut(sku)
    }

    /// Rows of `category` sorted by sku; empty for an unknown category.
    pub fn list_category(&self, category: &str) -> Vec<ProductRow> {
        self.by_category
            .get(category)
            .map(|rows| rows.values().cloned().collect())
            .unwrap_or_default()
    }

    /// Every category with at least one product, sorted.
    pub fn categories(&self) -> Vec<String> {
        self.by_category
            .iter()
            .filter(|(_, rows)| !rows.is_empty())
            .map(|(c, _)| c.clone())
            .collect()
    }

    /// Position of the last applied event.
    pub fn checkpoint(&self) -> u64 {
        self.checkpoint
    }
}

/// Copies new events from the write model's log into the read model. It
/// holds no state: the view's checkpoint is the only bookmark.
#[derive(Debug, Default, Clone, Copy)]
pub struct CatalogProjector;

impl CatalogProjector {
    /// Applies every event after the view's checkpoint and returns how many.
    /// Reading from the checkpoint, not from the start, is what makes a
    /// second call apply nothing.
    pub fn project(&self, write_model: &CatalogWriteModel, view: &mut ProductListView) -> usize {
        let events = write_model.events_after(view.checkpoint());
        for event in events {
            view.apply(event);
        }
        events.len()
    }

    /// How many events the view has not seen yet.
    pub fn lag(&self, write_model: &CatalogWriteModel, view: &ProductListView) -> u64 {
        write_model.last_position() - view.checkpoint()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn row(sku: &str, name: &str, price_cents: i64, in_stock: bool) -> ProductRow {
        ProductRow {
            sku: sku.into(),
            name: name.into(),
            price_cents,
            in_stock,
        }
    }

    #[test]
    fn commands_record_events_with_positions() {
        let mut w = CatalogWriteModel::new();
        w.create_product("p1", "Mug", "kitchen", 1200).unwrap();
        w.change_price("p1", 999).unwrap();
        w.adjust_stock("p1", 4).unwrap();
        assert_eq!(
            w.events_after(1),
            &[
                CatalogEvent::PriceChanged {
                    position: 2,
                    sku: "p1".into(),
                    price_cents: 999
                },
                CatalogEvent::StockAdjusted {
                    position: 3,
                    sku: "p1".into(),
                    delta: 4,
                    quantity: 4
                },
            ]
        );
        assert_eq!(w.last_position(), 3);
        assert!(w.events_after(9).is_empty());
    }

    #[test]
    fn read_side_is_stale_until_projected() {
        let (mut w, mut v) = (CatalogWriteModel::new(), ProductListView::new());
        w.create_product("p1", "Mug", "kitchen", 1200).unwrap();
        assert!(v.list_category("kitchen").is_empty());
        assert_eq!(CatalogProjector.lag(&w, &v), 1);
        assert_eq!(CatalogProjector.project(&w, &mut v), 1);
        assert_eq!(
            v.list_category("kitchen"),
            vec![row("p1", "Mug", 1200, false)]
        );
        w.adjust_stock("p1", 2).unwrap();
        assert!(!v.list_category("kitchen")[0].in_stock);
        CatalogProjector.project(&w, &mut v);
        assert!(v.list_category("kitchen")[0].in_stock);
        assert_eq!(CatalogProjector.lag(&w, &v), 0);
    }

    #[test]
    fn rows_and_categories_are_sorted() {
        let (mut w, mut v) = (CatalogWriteModel::new(), ProductListView::new());
        w.create_product("b2", "Pan", "kitchen", 2500).unwrap();
        w.create_product("a1", "Lamp", "living", 4000).unwrap();
        w.create_product("a3", "Bowl", "kitchen", 800).unwrap();
        CatalogProjector.project(&w, &mut v);
        let skus: Vec<String> = v
            .list_category("kitchen")
            .into_iter()
            .map(|r| r.sku)
            .collect();
        assert_eq!(skus, ["a3", "b2"]);
        assert_eq!(v.categories(), ["kitchen", "living"]);
        assert!(v.list_category("garden").is_empty());
    }

    #[test]
    fn commands_are_validated() {
        let mut w = CatalogWriteModel::new();
        for (sku, name, category, price) in [
            ("", "Mug", "k", 1),
            ("p1", "", "k", 1),
            ("p1", "Mug", "", 1),
            ("p1", "Mug", "k", 0),
            ("p1", "Mug", "k", -5),
        ] {
            assert!(w.create_product(sku, name, category, price).is_err());
        }
        w.create_product("p1", "Mug", "k", 100).unwrap();
        assert!(w.create_product("p1", "Cup", "k", 100).is_err());
        assert!(w.change_price("p9", 100).is_err());
        assert!(w.change_price("p1", 0).is_err());
        assert!(w.adjust_stock("p9", 1).is_err());
        assert!(w.adjust_stock("p1", 0).is_err());
        assert!(w.adjust_stock("p1", -1).is_err());
        assert_eq!(w.last_position(), 1);
    }

    #[test]
    fn stock_down_to_zero_and_same_price_are_accepted() {
        let mut w = CatalogWriteModel::new();
        w.create_product("p1", "Mug", "k", 100).unwrap();
        w.change_price("p1", 100).unwrap();
        w.adjust_stock("p1", 3).unwrap();
        w.adjust_stock("p1", -3).unwrap();
        assert!(matches!(
            w.events_after(3),
            [CatalogEvent::StockAdjusted { quantity: 0, .. }]
        ));
    }

    #[test]
    fn view_can_be_rebuilt_from_scratch() {
        let (mut w, mut v) = (CatalogWriteModel::new(), ProductListView::new());
        w.create_product("p1", "Mug", "k", 100).unwrap();
        w.change_price("p1", 150).unwrap();
        CatalogProjector.project(&w, &mut v);
        let mut fresh = ProductListView::new();
        assert_eq!(CatalogProjector.project(&w, &mut fresh), 2);
        assert_eq!(fresh.list_category("k"), v.list_category("k"));
    }
}
