/**
 * Catalogue page that loads products and keeps filtering responsive with
 * useDeferredValue for search and useTransition for selects.
 *
 * @author Animesh Kumar Dubey
 */
import { useCallback, useDeferredValue, useMemo, useState, useTransition } from 'react';
import { addToCart, canAdd, clearCart, initialCart, type CartState } from '../logic/cart';
import { categories, filterProducts, SORT_OPTIONS, type Product, type SortKey } from '../logic/catalog';
import { CartSummary } from './CartSummary';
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
  // The search box is urgent: every keystroke must show up at once. The
  // list follows a *deferred* copy of it, which React may render later (and
  // abandon if you type again), so typing never waits for the list.
  const [search, setSearch] = useState('');
  const deferredSearch = useDeferredValue(search);

  // The selects use the other React 18 tool, a transition: the select's own
  // value updates urgently, the list options update inside startTransition,
  // and isPending tells us the list is catching up.
  const [category, setCategory] = useState('all');
  const [sort, setSort] = useState<SortKey>('name');
  const [listOptions, setListOptions] = useState<{ category: string; sort: SortKey }>({ category: 'all', sort: 'name' });
  const [isPending, startTransition] = useTransition();

  const [cart, setCart] = useState<CartState>(initialCart);

  const visible = useMemo(
    () => filterProducts(products, { search: deferredSearch, ...listOptions }),
    [products, deferredSearch, listOptions],
  );
  const stale = isPending || search !== deferredSearch;

  // useCallback keeps the same function between renders, so the memoised
  // ProductList is not re-rendered just because the parent was.
  const onAdd = useCallback(
    (id: number) => setCart((c) => (canAdd(c, products, id) ? addToCart(c, products, id) : c)),
    [products],
  );

  return (
    <>
      <div className="filters">
        <label>
          Search
          <input data-testid="search" type="search" value={search} onChange={(e) => setSearch(e.target.value)} />
        </label>
        <label>
          Category
          <select
            data-testid="category"
            value={category}
            onChange={(e) => {
              const value = e.target.value;
              setCategory(value);
              startTransition(() => setListOptions((o) => ({ ...o, category: value })));
            }}
          >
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
          <select
            data-testid="sort"
            value={sort}
            onChange={(e) => {
              const value = e.target.value as SortKey;
              setSort(value);
              startTransition(() => setListOptions((o) => ({ ...o, sort: value })));
            }}
          >
            {SORT_OPTIONS.map((o) => (
              <option key={o.value} value={o.value}>
                {o.label}
              </option>
            ))}
          </select>
        </label>
      </div>
      {/* aria-busy + dimming: the old list stays visible while the new one renders. */}
      <div aria-busy={stale} style={{ opacity: stale ? 0.6 : 1 }}>
        <ProductList products={visible} cart={cart} allProducts={products} onAdd={onAdd} />
      </div>
      <CartSummary cart={cart} products={products} onClear={() => setCart(clearCart())} />
    </>
  );
}
