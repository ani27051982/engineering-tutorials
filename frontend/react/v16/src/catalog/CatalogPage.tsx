/**
 * Hooks-based catalogue page that loads products, filters and sorts them with
 * useMemo, manages the cart and shows an add toast.
 *
 * @author Animesh Kumar Dubey
 */
import React, { useCallback, useMemo, useState } from 'react';
import { addToCart, canAdd, clearCart, initialCart, type CartState } from '../logic/cart';
import { categories, DEFAULT_QUERY, filterProducts, SORT_OPTIONS, type CatalogQuery, type Product, type SortKey } from '../logic/catalog';
import { CartSummary } from './CartSummary';
import { CartToast } from './CartToast';
import { ProductList } from './ProductList';
import { fetchProducts } from './productsApi';
import { useProducts } from './useProducts';

/** Props exist so unit tests can pass a fake loader; the app loads over HTTP. */
export interface CatalogPageProps {
  loadProducts?: (signal: AbortSignal) => Promise<Product[]>;
}

/** The product catalogue: loading, search/filter/sort and the cart. */
export function CatalogPage({ loadProducts = fetchProducts }: CatalogPageProps) {
  const state = useProducts(loadProducts);
  return (
    <>
      <h1>Catalog</h1>
      {state.status === 'loading' && <p>Loading products…</p>}
      {state.status === 'error' && <p role="alert">Could not load products</p>}
      {state.status === 'ready' && <Catalog products={state.products} />}
    </>
  );
}

function Catalog({ products }: { products: Product[] }) {
  // One state object for the three controls. Every keystroke re-filters
  // synchronously; with twelve products that is instant.
  const [query, setQuery] = useState<CatalogQuery>(DEFAULT_QUERY);
  const [cart, setCart] = useState<CartState>(initialCart);

  const visible = useMemo(() => filterProducts(products, query), [products, query]);

  // Functional updates: each change starts from the latest state, never a
  // stale copy captured by the closure.
  const update = (patch: Partial<CatalogQuery>) => setQuery((q) => ({ ...q, ...patch }));

  // useCallback keeps the same function between renders, so the memoised
  // ProductList is not re-rendered just because the parent was.
  const [toast, setToast] = useState<string | null>(null);
  const onAdd = useCallback(
    (id: number) => {
      setCart((c) => (canAdd(c, products, id) ? addToCart(c, products, id) : c));
      const product = products.find((p) => p.id === id);
      if (product) setToast(`Added ${product.name} to the cart`);
    },
    [products],
  );
  const hideToast = useCallback(() => setToast(null), []);

  return (
    <>
      <div className="filters">
        <label>
          Search
          <input data-testid="search" type="search" value={query.search} onChange={(e) => update({ search: e.target.value })} />
        </label>
        <label>
          Category
          <select data-testid="category" value={query.category} onChange={(e) => update({ category: e.target.value })}>
            <option value="all">All categories</option>
            {categories(products).map((c) => (
              <option key={c} value={c}>
                {c}
              </option>
            ))}
          </select>
        </label>
        <label>
          Sort by
          <select data-testid="sort" value={query.sort} onChange={(e) => update({ sort: e.target.value as SortKey })}>
            {SORT_OPTIONS.map((o) => (
              <option key={o.value} value={o.value}>
                {o.label}
              </option>
            ))}
          </select>
        </label>
      </div>
      <ProductList products={visible} cart={cart} allProducts={products} onAdd={onAdd} />
      <CartSummary cart={cart} products={products} onClear={() => setCart(clearCart())} />
      <CartToast message={toast} onDone={hideToast} />
    </>
  );
}
