// Package backendforfrontend shows the Backend for Frontend (BFF) pattern:
// one backend per kind of client, in front of a shared domain service.
//
// A phone and a desktop browser want different things from the same product
// data. The mobile app wants few fields, small pages, thumbnails and a "next
// page" pointer for infinite scroll; the website wants every field, bigger
// numbered pages and related items in the same response. A single
// general-purpose API (Catalog) fits neither: mobile over-fetches
// (description, full-size image, stock, weight), and web under-fetches (one
// extra call per product for related items). Each BFF calls the general
// service and shapes its output for exactly one client; domain logic stays
// in the domain service.
//
// The response types carry json tags: they are what the BFF sends on the
// wire. Behaviour matches fixtures/regression/backendforfrontend.json.
//
// Author: Animesh Kumar Dubey
package backendforfrontend

import (
	"errors"
	"fmt"
	"math"
)

// Sentinel errors.
var (
	// ErrUnknownProduct: no product has this id.
	ErrUnknownProduct = errors.New("backendforfrontend: unknown product")
	// ErrInvalidPage: pages are 1-based; a page below 1 is a client bug.
	ErrInvalidPage = errors.New("backendforfrontend: invalid page")
	// ErrInvalidConfig: a page size below 1 or a negative related limit.
	ErrInvalidConfig = errors.New("backendforfrontend: invalid config")
)

// Product is the domain model. Stock and WeightGrams are never sent to a
// client as they are.
type Product struct {
	ID          string `json:"id"`
	Name        string `json:"name"`
	Description string `json:"description"`
	PriceCents  int64  `json:"price_cents"`
	ImageURL    string `json:"image_url"`
	Category    string `json:"category"`
	Stock       int    `json:"stock"`
	WeightGrams int    `json:"weight_grams"`
}

// Catalog is the general-purpose product domain service shared by every
// client. It is read-only after construction.
type Catalog struct {
	products []Product
}

// NewCatalog keeps the products in the given order (the order lists and
// related items use).
func NewCatalog(products []Product) *Catalog {
	return &Catalog{products: append([]Product(nil), products...)}
}

// Count returns the number of products.
func (c *Catalog) Count() int { return len(c.products) }

// ListProducts returns products offset..offset+limit (empty past the end).
func (c *Catalog) ListProducts(offset, limit int) []Product {
	if offset >= len(c.products) {
		return nil
	}
	return c.products[offset:min(len(c.products), offset+limit)]
}

// pageOffset is (page-1)*pageSize, or math.MaxInt where that would wrap around:
// a huge page number must stay past the end, not land on page 1 again.
func pageOffset(page, pageSize int) int {
	if page-1 > math.MaxInt/pageSize {
		return math.MaxInt
	}
	return (page - 1) * pageSize
}

// GetProduct returns one product or ErrUnknownProduct.
func (c *Catalog) GetProduct(id string) (Product, error) {
	for _, p := range c.products {
		if p.ID == id {
			return p, nil
		}
	}
	return Product{}, fmt.Errorf("%w: %q", ErrUnknownProduct, id)
}

// RelatedProducts returns up to limit products of the same category, in
// catalog order, the product itself excluded.
func (c *Catalog) RelatedProducts(id string, limit int) ([]Product, error) {
	product, err := c.GetProduct(id)
	if err != nil {
		return nil, err
	}
	var out []Product
	for _, p := range c.products {
		if len(out) == limit {
			break
		}
		if p.Category == product.Category && p.ID != id {
			out = append(out, p)
		}
	}
	return out, nil
}

// ThumbnailURL is the 200-pixel rendition of an image (an image CDN resizes
// on the fly).
func ThumbnailURL(imageURL string) string { return imageURL + "?w=200" }

// MobileProductCard is a list row on a phone: four fields and a thumbnail.
type MobileProductCard struct {
	ID           string `json:"id"`
	Name         string `json:"name"`
	PriceCents   int64  `json:"price_cents"`
	ThumbnailURL string `json:"thumbnail_url"`
}

// MobileProductPage is a page for infinite scroll; NextPage is nil at the end.
type MobileProductPage struct {
	Items    []MobileProductCard `json:"items"`
	NextPage *int                `json:"next_page"`
}

// MobileProductDetail is the product screen on a phone. InStock is derived;
// the stock count stays private.
type MobileProductDetail struct {
	ID           string `json:"id"`
	Name         string `json:"name"`
	PriceCents   int64  `json:"price_cents"`
	ThumbnailURL string `json:"thumbnail_url"`
	InStock      bool   `json:"in_stock"`
}

// MobileBFF is the backend for the mobile app: lean payloads, small pages.
type MobileBFF struct {
	catalog  *Catalog
	pageSize int
}

// DefaultMobilePageSize: phones show few rows at a time.
const DefaultMobilePageSize = 2

// NewMobileBFF returns a mobile BFF; pageSize must be at least 1.
func NewMobileBFF(catalog *Catalog, pageSize int) (*MobileBFF, error) {
	if pageSize < 1 {
		return nil, fmt.Errorf("%w: page size %d", ErrInvalidConfig, pageSize)
	}
	return &MobileBFF{catalog, pageSize}, nil
}

// ProductList returns one page of product cards; a page past the end is
// empty, a page below 1 is ErrInvalidPage.
func (m *MobileBFF) ProductList(page int) (MobileProductPage, error) {
	if page < 1 {
		return MobileProductPage{}, fmt.Errorf("%w: pages start at 1, got %d", ErrInvalidPage, page)
	}
	offset := pageOffset(page, m.pageSize)
	out := MobileProductPage{Items: []MobileProductCard{}} // [] not null in JSON
	for _, p := range m.catalog.ListProducts(offset, m.pageSize) {
		out.Items = append(out.Items, MobileProductCard{p.ID, p.Name, p.PriceCents, ThumbnailURL(p.ImageURL)})
	}
	// Compare with the catalog size, not "this page is full": a full last
	// page has no next page.
	if offset < m.catalog.Count()-m.pageSize {
		next := page + 1
		out.NextPage = &next
	}
	return out, nil
}

// ProductDetail returns the product screen or ErrUnknownProduct.
func (m *MobileBFF) ProductDetail(id string) (MobileProductDetail, error) {
	p, err := m.catalog.GetProduct(id)
	if err != nil {
		return MobileProductDetail{}, err
	}
	return MobileProductDetail{p.ID, p.Name, p.PriceCents, ThumbnailURL(p.ImageURL), p.Stock > 0}, nil
}

// WebProductView is a product as the website lists it.
type WebProductView struct {
	ID          string `json:"id"`
	Name        string `json:"name"`
	Description string `json:"description"`
	PriceCents  int64  `json:"price_cents"`
	ImageURL    string `json:"image_url"`
	Category    string `json:"category"`
	InStock     bool   `json:"in_stock"`
}

// WebProductPage is a numbered page, as a desktop pager needs it.
type WebProductPage struct {
	Items      []WebProductView `json:"items"`
	Page       int              `json:"page"`
	PageSize   int              `json:"page_size"`
	TotalItems int              `json:"total_items"`
	TotalPages int              `json:"total_pages"`
}

// RelatedItem is a small card for the "you may also like" strip.
type RelatedItem struct {
	ID         string `json:"id"`
	Name       string `json:"name"`
	PriceCents int64  `json:"price_cents"`
}

// WebProductDetail is the full product page with related items included.
// The embedded view's fields are promoted, also in JSON.
type WebProductDetail struct {
	WebProductView
	Related []RelatedItem `json:"related"`
}

// WebBFF is the backend for the website: full details, bigger pages,
// related items.
type WebBFF struct {
	catalog      *Catalog
	pageSize     int
	relatedLimit int
}

// Defaults for the website.
const (
	DefaultWebPageSize     = 4
	DefaultWebRelatedLimit = 3
)

// NewWebBFF returns a web BFF; pageSize >= 1 and relatedLimit >= 0.
func NewWebBFF(catalog *Catalog, pageSize, relatedLimit int) (*WebBFF, error) {
	if pageSize < 1 || relatedLimit < 0 {
		return nil, fmt.Errorf("%w: page size %d, related limit %d", ErrInvalidConfig, pageSize, relatedLimit)
	}
	return &WebBFF{catalog, pageSize, relatedLimit}, nil
}

func webView(p Product) WebProductView {
	return WebProductView{p.ID, p.Name, p.Description, p.PriceCents, p.ImageURL, p.Category, p.Stock > 0}
}

// ProductList returns one numbered page; a page past the end is empty, a
// page below 1 is ErrInvalidPage.
func (w *WebBFF) ProductList(page int) (WebProductPage, error) {
	if page < 1 {
		return WebProductPage{}, fmt.Errorf("%w: pages start at 1, got %d", ErrInvalidPage, page)
	}
	total := w.catalog.Count()
	out := WebProductPage{Items: []WebProductView{}, Page: page, PageSize: w.pageSize, TotalItems: total,
		TotalPages: (total + w.pageSize - 1) / w.pageSize} // integer ceil
	for _, p := range w.catalog.ListProducts(pageOffset(page, w.pageSize), w.pageSize) {
		out.Items = append(out.Items, webView(p))
	}
	return out, nil
}

// ProductDetail returns the product page with related items aggregated
// server-side (one browser request instead of one per related product).
func (w *WebBFF) ProductDetail(id string) (WebProductDetail, error) {
	p, err := w.catalog.GetProduct(id)
	if err != nil {
		return WebProductDetail{}, err
	}
	related, err := w.catalog.RelatedProducts(id, w.relatedLimit)
	if err != nil {
		return WebProductDetail{}, err
	}
	out := WebProductDetail{WebProductView: webView(p), Related: []RelatedItem{}}
	for _, r := range related {
		out.Related = append(out.Related, RelatedItem{r.ID, r.Name, r.PriceCents})
	}
	return out, nil
}
