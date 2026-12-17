/**
 * Catalogue page that reads a products promise with use under Suspense and an
 * error boundary, with deferred search and transitions.
 *
 * @author Animesh Kumar Dubey
 */
import { Suspense, use, useCallback, useDeferredValue, useMemo, useState, useTransition } from 'react';
import { ErrorBoundary } from '../app/ErrorBoundary';
import { addToCart, canAdd, clearCart, initialCart, type CartState } from '../logic/cart';
import { categories, filterProducts, SORT_OPTIONS, type Product, type SortKey } from '../logic/catalog';
import { CartSummary } from './CartSummary';
import { ProductList } from './ProductList';
import { fetchProducts } from './productsApi';

/** Props exist so unit tests can pass a fake loader; the app loads over HTTP. */
export interface CatalogPageProps {
  loadProducts?: () => Promise<Product[]>;
}

/**
 * The product catalogue.
 *
 * React 19 idiom: the page starts the request once (the lazy `useState`
 * initialiser) and hands the *promise* down. The child reads it with
 * `use(promise)`, which suspends until it resolves; `<Suspense>` shows the
 * loading text meanwhile and the error boundary shows the failure. No
 * effect, no loading/error state, no AbortController bookkeeping.
 */
export function CatalogPage({ loadProducts = fetchProducts }: CatalogPageProps) {
  // Created here, outside the suspending child: a promise created during
  // the child's render would be a new one on every retry and never settle.
  const [productsPromise] = useState(() => loadProducts());
  return (
    <>
      <title>Catalog · React 19 tutorial</title>
      <h1>Catalog</h1>
      <ErrorBoundary fallback={<p role="alert">Could not load products</p>}>
        <Suspense fallback={<p>Loading products…</p>}>
          <LoadedCatalog productsPromise={productsPromise} />
        </Suspense>
      </ErrorBoundary>
    </>
  );
}

function LoadedCatalog({ productsPromise }: { productsPromise: Promise<Product[]> }) {
  const products = use(productsPromise);
  return <Catalog products={products} />;
}

function Catalog({ products }: { products: Product[] }) {
  // Unchanged from React 18: the search box is urgent, the list follows a
  // *deferred* copy of it, so typing never waits for the list.
  const [search, setSearch] = useState('');
  const deferredSearch = useDeferredValue(search);

  // The selects update the list inside a transition (React 18 API).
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
