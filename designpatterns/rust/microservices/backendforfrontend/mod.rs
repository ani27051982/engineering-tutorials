//! # Backend for Frontend (BFF)
//!
//! One backend per kind of client. A single general-purpose
//! [`CatalogService`] (the product domain service) sits behind a
//! [`MobileBff`] and a [`WebBff`], and each shapes the same data for its
//! client:
//!
//! * **Mobile**: four fields and a thumbnail per product, small pages, and a
//!   `next_page` pointer for infinite scroll.
//! * **Web**: full details, bigger numbered pages, and related items
//!   aggregated server-side so the browser makes one request.
//!
//! Why one general API fits neither: it must send the union of every
//! client's fields (the phone downloads descriptions, full-size images and
//! internal fields such as `stock` and `weight_grams`), one page size is too
//! big for a phone and too small for a desktop grid, and the web page needs
//! extra round trips for related items.
//!
//! Behaviour matches `designpatterns/fixtures/regression/backendforfrontend.json`.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;
use std::rc::Rc;

/// Why a BFF or catalog operation failed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum BffError {
    /// No product has this id.
    UnknownProduct(String),
    /// Pages start at 1.
    InvalidPage(usize),
    /// A page size below 1.
    InvalidConfig(String),
}

impl fmt::Display for BffError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            BffError::UnknownProduct(id) => write!(f, "unknown product {id}"),
            BffError::InvalidPage(p) => write!(f, "pages start at 1, got {p}"),
            BffError::InvalidConfig(m) => write!(f, "invalid config: {m}"),
        }
    }
}

impl std::error::Error for BffError {}

/// The domain model. `stock` and `weight_grams` are never sent to a client
/// as they are.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Product {
    /// Product id.
    pub id: String,
    /// Display name.
    pub name: String,
    /// Long description (web only).
    pub description: String,
    /// Price in cents.
    pub price_cents: u64,
    /// Full-size image.
    pub image_url: String,
    /// Category, used for related items.
    pub category: String,
    /// Units in stock (internal).
    pub stock: u32,
    /// Shipping weight (internal).
    pub weight_grams: u32,
}

/// The general-purpose product domain service shared by every client. It
/// knows nothing about screens.
#[derive(Debug, Clone, Default)]
pub struct CatalogService {
    products: Vec<Product>,
}

impl CatalogService {
    /// A catalog in the given order (the order lists and related items use).
    pub fn new(products: Vec<Product>) -> Self {
        CatalogService { products }
    }

    /// Number of products.
    pub fn count(&self) -> usize {
        self.products.len()
    }

    /// Up to `limit` products starting at `offset` (empty past the end).
    pub fn list_products(&self, offset: usize, limit: usize) -> &[Product] {
        let start = offset.min(self.products.len());
        let end = start.saturating_add(limit).min(self.products.len());
        &self.products[start..end]
    }

    /// One product, or [`BffError::UnknownProduct`].
    pub fn get_product(&self, id: &str) -> Result<&Product, BffError> {
        self.products
            .iter()
            .find(|p| p.id == id)
            .ok_or_else(|| BffError::UnknownProduct(id.to_string()))
    }

    /// Products in the same category, catalog order, the product itself
    /// excluded, at most `limit`.
    pub fn related_products(&self, id: &str, limit: usize) -> Result<Vec<&Product>, BffError> {
        let product = self.get_product(id)?;
        Ok(self
            .products
            .iter()
            .filter(|p| p.category == product.category && p.id != product.id)
            .take(limit)
            .collect())
    }
}

/// The mobile app's small rendition of an image: `image_url + "?w=200"`.
pub fn thumbnail_url(image_url: &str) -> String {
    format!("{image_url}?w=200")
}

// Pages are 1-based; 0 is the classic off-by-one and is rejected loudly.
fn offset_of(page: usize, page_size: usize) -> Result<usize, BffError> {
    if page < 1 {
        return Err(BffError::InvalidPage(page));
    }
    Ok((page - 1).saturating_mul(page_size))
}

fn check_page_size(page_size: usize) -> Result<(), BffError> {
    if page_size < 1 {
        return Err(BffError::InvalidConfig("page size must be >= 1".into()));
    }
    Ok(())
}

/// A list row on a phone: four fields and a thumbnail.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MobileProductCard {
    /// Product id.
    pub id: String,
    /// Display name.
    pub name: String,
    /// Price in cents.
    pub price_cents: u64,
    /// Small image.
    pub thumbnail_url: String,
}

/// A page for infinite scroll.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MobileProductPage {
    /// The cards on this page.
    pub items: Vec<MobileProductCard>,
    /// `page + 1` when more products follow, else `None`.
    pub next_page: Option<usize>,
}

/// The product screen on a phone. `in_stock` is derived; the stock count
/// stays private.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MobileProductDetail {
    /// Product id.
    pub id: String,
    /// Display name.
    pub name: String,
    /// Price in cents.
    pub price_cents: u64,
    /// Small image.
    pub thumbnail_url: String,
    /// `stock > 0`.
    pub in_stock: bool,
}

/// Backend for the mobile app: lean payloads, small pages.
///
/// ```
/// use std::rc::Rc;
/// use designpatterns::microservices::backendforfrontend::*;
/// let shoe = Product { id: "p1".into(), name: "Shoe".into(), description: "Light".into(),
///     price_cents: 8999, image_url: "https://img/p1.jpg".into(), category: "shoes".into(),
///     stock: 0, weight_grams: 640 };
/// let mobile = MobileBff::new(Rc::new(CatalogService::new(vec![shoe])), MobileBff::DEFAULT_PAGE_SIZE).unwrap();
/// let d = mobile.product_detail("p1").unwrap();
/// assert_eq!((d.thumbnail_url.as_str(), d.in_stock), ("https://img/p1.jpg?w=200", false));
/// ```
#[derive(Debug, Clone)]
pub struct MobileBff {
    catalog: Rc<CatalogService>,
    page_size: usize,
}

impl MobileBff {
    /// Phones show few rows at a time.
    pub const DEFAULT_PAGE_SIZE: usize = 2;

    /// A mobile BFF over `catalog`; `page_size` must be at least 1.
    pub fn new(catalog: Rc<CatalogService>, page_size: usize) -> Result<Self, BffError> {
        check_page_size(page_size)?;
        Ok(MobileBff { catalog, page_size })
    }

    /// Page `page` (1-based). A page past the end is empty, not an error.
    pub fn product_list(&self, page: usize) -> Result<MobileProductPage, BffError> {
        let offset = offset_of(page, self.page_size)?;
        let items = self
            .catalog
            .list_products(offset, self.page_size)
            .iter()
            .map(|p| MobileProductCard {
                id: p.id.clone(),
                name: p.name.clone(),
                price_cents: p.price_cents,
                thumbnail_url: thumbnail_url(&p.image_url),
            })
            .collect();
        // Compare with the total, not "this page is full": a full last page
        // must not promise a next one.
        let more = offset.saturating_add(self.page_size) < self.catalog.count();
        Ok(MobileProductPage {
            items,
            next_page: more.then_some(page + 1),
        })
    }

    /// The product screen.
    pub fn product_detail(&self, id: &str) -> Result<MobileProductDetail, BffError> {
        let p = self.catalog.get_product(id)?;
        Ok(MobileProductDetail {
            id: p.id.clone(),
            name: p.name.clone(),
            price_cents: p.price_cents,
            thumbnail_url: thumbnail_url(&p.image_url),
            in_stock: p.stock > 0,
        })
    }
}

/// A product as the website lists it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WebProductView {
    /// Product id.
    pub id: String,
    /// Display name.
    pub name: String,
    /// Long description.
    pub description: String,
    /// Price in cents.
    pub price_cents: u64,
    /// Full-size image.
    pub image_url: String,
    /// Category.
    pub category: String,
    /// `stock > 0`.
    pub in_stock: bool,
}

impl WebProductView {
    fn of(p: &Product) -> Self {
        WebProductView {
            id: p.id.clone(),
            name: p.name.clone(),
            description: p.description.clone(),
            price_cents: p.price_cents,
            image_url: p.image_url.clone(),
            category: p.category.clone(),
            in_stock: p.stock > 0,
        }
    }
}

/// A numbered page, as a desktop pager needs it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WebProductPage {
    /// The products on this page.
    pub items: Vec<WebProductView>,
    /// This page (1-based).
    pub page: usize,
    /// Products per page.
    pub page_size: usize,
    /// Products in the catalog.
    pub total_items: usize,
    /// `ceil(total_items / page_size)`.
    pub total_pages: usize,
}

/// A small card for the "you may also like" strip.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RelatedItem {
    /// Product id.
    pub id: String,
    /// Display name.
    pub name: String,
    /// Price in cents.
    pub price_cents: u64,
}

/// The full product page, with related items already included.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WebProductDetail {
    /// The product's web fields.
    pub product: WebProductView,
    /// Same category, catalog order, at most the BFF's related limit.
    pub related: Vec<RelatedItem>,
}

/// Backend for the website: full details, bigger pages, related items.
#[derive(Debug, Clone)]
pub struct WebBff {
    catalog: Rc<CatalogService>,
    page_size: usize,
    related_limit: usize,
}

impl WebBff {
    /// Desktop grids show more rows.
    pub const DEFAULT_PAGE_SIZE: usize = 4;
    /// Related items shown on a product page.
    pub const DEFAULT_RELATED_LIMIT: usize = 3;

    /// A web BFF over `catalog`; `page_size` must be at least 1.
    pub fn new(
        catalog: Rc<CatalogService>,
        page_size: usize,
        related_limit: usize,
    ) -> Result<Self, BffError> {
        check_page_size(page_size)?;
        Ok(WebBff {
            catalog,
            page_size,
            related_limit,
        })
    }

    /// Page `page` (1-based) with totals for a pager. Past the end: empty.
    pub fn product_list(&self, page: usize) -> Result<WebProductPage, BffError> {
        let offset = offset_of(page, self.page_size)?;
        let total_items = self.catalog.count();
        Ok(WebProductPage {
            items: self
                .catalog
                .list_products(offset, self.page_size)
                .iter()
                .map(WebProductView::of)
                .collect(),
            page,
            page_size: self.page_size,
            total_items,
            total_pages: total_items.div_ceil(self.page_size),
        })
    }

    /// The product page, with related items aggregated in one response.
    pub fn product_detail(&self, id: &str) -> Result<WebProductDetail, BffError> {
        let p = self.catalog.get_product(id)?;
        let related = self
            .catalog
            .related_products(id, self.related_limit)?
            .into_iter()
            .map(|r| RelatedItem {
                id: r.id.clone(),
                name: r.name.clone(),
                price_cents: r.price_cents,
            })
            .collect();
        Ok(WebProductDetail {
            product: WebProductView::of(p),
            related,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn product(id: &str, category: &str, stock: u32) -> Product {
        Product {
            id: id.into(),
            name: format!("name-{id}"),
            description: format!("about {id}"),
            price_cents: 1000,
            image_url: format!("https://img/{id}.jpg"),
            category: category.into(),
            stock,
            weight_grams: 500,
        }
    }

    fn catalog() -> Rc<CatalogService> {
        Rc::new(CatalogService::new(vec![
            product("p1", "shoes", 3),
            product("p2", "shoes", 0),
            product("p3", "jackets", 1),
            product("p4", "shoes", 2),
            product("p5", "socks", 9),
        ]))
    }

    fn mobile() -> MobileBff {
        MobileBff::new(catalog(), 2).unwrap()
    }

    fn web() -> WebBff {
        WebBff::new(catalog(), 4, 3).unwrap()
    }

    #[test]
    fn mobile_pages_are_small_with_thumbnails() {
        let page = mobile().product_list(1).unwrap();
        assert_eq!(page.items.len(), 2);
        assert_eq!(page.items[0].thumbnail_url, "https://img/p1.jpg?w=200");
        assert_eq!(page.next_page, Some(2));
        assert_eq!(mobile().product_list(3).unwrap().next_page, None);
    }

    #[test]
    fn page_past_the_end_is_empty() {
        let page = mobile().product_list(9).unwrap();
        assert!(page.items.is_empty());
        assert_eq!(page.next_page, None);
        assert!(web().product_list(3).unwrap().items.is_empty());
    }

    #[test]
    fn page_zero_is_an_error_for_both() {
        assert_eq!(
            mobile().product_list(0).unwrap_err(),
            BffError::InvalidPage(0)
        );
        assert_eq!(web().product_list(0).unwrap_err(), BffError::InvalidPage(0));
    }

    #[test]
    fn web_pages_carry_totals() {
        let page = web().product_list(2).unwrap();
        assert_eq!(page.items.len(), 1);
        assert_eq!(
            (
                page.page,
                page.page_size,
                page.total_items,
                page.total_pages
            ),
            (2, 4, 5, 2)
        );
        assert_eq!(page.items[0].description, "about p5");
    }

    #[test]
    fn mobile_detail_hides_the_stock_count() {
        let d = mobile().product_detail("p2").unwrap();
        assert!(!d.in_stock);
        assert_eq!(d.thumbnail_url, "https://img/p2.jpg?w=200");
    }

    #[test]
    fn web_detail_includes_related_items_in_catalog_order() {
        let d = web().product_detail("p2").unwrap();
        let ids: Vec<&str> = d.related.iter().map(|r| r.id.as_str()).collect();
        assert_eq!(ids, ["p1", "p4"]);
        assert_eq!(d.product.image_url, "https://img/p2.jpg");
        assert!(web().product_detail("p5").unwrap().related.is_empty());
    }

    #[test]
    fn related_items_respect_the_limit() {
        let w = WebBff::new(catalog(), 4, 1).unwrap();
        assert_eq!(w.product_detail("p1").unwrap().related.len(), 1);
    }

    #[test]
    fn unknown_product_is_an_error_for_both() {
        assert!(matches!(
            mobile().product_detail("x"),
            Err(BffError::UnknownProduct(_))
        ));
        assert!(matches!(
            web().product_detail("x"),
            Err(BffError::UnknownProduct(_))
        ));
    }

    #[test]
    fn zero_page_size_is_rejected() {
        assert!(MobileBff::new(catalog(), 0).is_err());
        assert!(WebBff::new(catalog(), 0, 3).is_err());
    }

    #[test]
    fn list_products_clamps_past_the_end() {
        let c = catalog();
        assert_eq!(c.list_products(4, 10).len(), 1);
        assert!(c.list_products(10, 10).is_empty());
    }
}
