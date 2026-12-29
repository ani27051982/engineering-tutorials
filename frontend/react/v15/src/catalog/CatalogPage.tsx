/**
 * React 15 class catalogue page that loads products in componentDidMount and
 * handles search, category, sort and cart state.
 *
 * @author Animesh Kumar Dubey
 */
import PropTypes from 'prop-types';
import React, { Component } from 'react';
import { addToCart, canAdd, clearCart, initialCart, type CartState } from '../logic/cart';
import { categories, DEFAULT_QUERY, filterProducts, SORT_OPTIONS, type CatalogQuery, type Product, type SortKey } from '../logic/catalog';
import { CartSummary } from './CartSummary';
import { ProductList } from './ProductList';
import { fetchProducts } from './productsApi';

/** Props exist so unit tests can pass a fake loader; the app loads over HTTP. */
export interface CatalogPageProps {
  /** Optional: `defaultProps` supplies the real one. */
  loadProducts?: () => Promise<Product[]>;
}

interface CatalogState {
  status: 'loading' | 'error' | 'ready';
  products: Product[];
  query: CatalogQuery;
  cart: CartState;
}

/**
 * The product catalogue: loading, search/filter/sort and the cart.
 *
 * - Loads in `componentDidMount`, guarded by `this.mounted`, as the
 *   dashboard does.
 * - Every control is a *controlled* input whose value comes from state.
 * - Updates use the updater form `setState((prev) => next)`, so an update
 *   always starts from the latest state, never a stale `this.state`.
 * - The visible list is computed in `render`, not stored in state; the last
 *   result is remembered so that `ProductList` can skip rendering.
 */
export class CatalogPage extends Component<CatalogPageProps, CatalogState> {
  static propTypes = { loadProducts: PropTypes.func.isRequired };
  static defaultProps = { loadProducts: fetchProducts };

  state: CatalogState = { status: 'loading', products: [], query: DEFAULT_QUERY, cart: initialCart() };
  private mounted = false;

  componentDidMount() {
    this.mounted = true;
    // `!`: TypeScript's React 15 types do not know about defaultProps.
    this.props.loadProducts!().then(
      (products) => {
        if (this.mounted) this.setState(() => ({ status: 'ready', products }));
      },
      () => {
        if (this.mounted) this.setState(() => ({ status: 'error' }));
      },
    );
  }

  componentWillUnmount() {
    this.mounted = false;
  }

  updateQuery(patch: Partial<CatalogQuery>) {
    this.setState((prev) => ({ query: { ...prev.query, ...patch } }));
  }

  // A class-property arrow function is created once per instance, so the
  // PureComponent ProductList sees the same `onAdd` on every render.
  onAdd = (id: number) => {
    // Check against the latest state: a double click must not exceed the stock.
    this.setState((prev) => ({ cart: canAdd(prev.cart, prev.products, id) ? addToCart(prev.cart, prev.products, id) : prev.cart }));
  };

  // `filterProducts` builds a new array on every call, and a new array defeats
  // the PureComponent. So keep the last result until the products or the query
  // change (hooks later made this one line: useMemo).
  private lastVisible: { products: Product[]; query: CatalogQuery; result: Product[] } | null = null;

  private visibleProducts(products: Product[], query: CatalogQuery): Product[] {
    const last = this.lastVisible;
    if (last && last.products === products && last.query === query) return last.result;
    const result = filterProducts(products, query);
    this.lastVisible = { products, query, result };
    return result;
  }

  onClearCart = () => this.setState(() => ({ cart: clearCart() }));

  render() {
    const { status, products, query, cart } = this.state;
    return (
      <div>
        <h1>Catalog</h1>
        {status === 'loading' && <p>Loading products…</p>}
        {status === 'error' && <p role="alert">Could not load products</p>}
        {status === 'ready' && (
          <div>
            <div className="filters">
              <label>
                Search
                <input
                  data-testid="search"
                  type="search"
                  value={query.search}
                  onChange={(e) => this.updateQuery({ search: e.currentTarget.value })}
                />
              </label>
              <label>
                Category
                <select
                  data-testid="category"
                  value={query.category}
                  onChange={(e) => this.updateQuery({ category: e.currentTarget.value })}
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
                  value={query.sort}
                  onChange={(e) => this.updateQuery({ sort: e.currentTarget.value as SortKey })}
                >
                  {SORT_OPTIONS.map((o) => (
                    <option key={o.value} value={o.value}>
                      {o.label}
                    </option>
                  ))}
                </select>
              </label>
            </div>
            <ProductList products={this.visibleProducts(products, query)} cart={cart} allProducts={products} onAdd={this.onAdd} />
            <CartSummary cart={cart} products={products} onClear={this.onClearCart} />
          </div>
        )}
      </div>
    );
  }
}
