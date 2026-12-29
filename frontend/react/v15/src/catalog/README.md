# Catalog (React 15)

**Concept.** Load data over HTTP, then filter, sort and add to a cart, all
derived from three pieces of state: the products, the query and the cart.

| File | What it shows |
|---|---|
| `productsApi.ts` | the one function that knows the URL (`/api/products.json`) |
| `CatalogPage.tsx` | loading in `componentDidMount`, a `mounted` flag, controlled search and selects, `setState` updaters, `propTypes` + `defaultProps`, the filtered list computed in `render` and remembered for the `PureComponent` |
| `ProductList.tsx` | a `PureComponent` (15.3) with `propTypes` built from a `PropTypes.shape` |
| `CartSummary.tsx` | a presentational class fed by props |

**React 15 idiom: lifecycle methods.**

```tsx
export class CatalogPage extends Component<CatalogPageProps, CatalogState> {
  static propTypes = { loadProducts: PropTypes.func.isRequired };
  static defaultProps = { loadProducts: fetchProducts };   // tests pass a fake

  state: CatalogState = { status: 'loading', products: [], query: DEFAULT_QUERY, cart: initialCart() };
  private mounted = false;

  componentDidMount() {
    this.mounted = true;
    this.props.loadProducts!().then(
      (products) => { if (this.mounted) this.setState(() => ({ status: 'ready', products })); },
      () => { if (this.mounted) this.setState(() => ({ status: 'error' })); },
    );
  }

  componentWillUnmount() {
    this.mounted = false;   // a late response must not call setState
  }
}
```

The request starts in `componentDidMount`: the component is in the DOM,
and on a server render (where `componentDidMount` never runs) nothing is
fetched twice. `onAdd` is a class-property arrow function, created once per
instance, so `ProductList`'s shallow comparison sees the same function on
every render. The filtered list needs the same care: `filterProducts`
returns a new array each time, so `visibleProducts()` keeps the last result
until the products or the query change. One prop that is new on every render
is enough to make a `PureComponent` render every time.

(The `!` after `loadProducts` is for TypeScript: the React 15 type
definitions do not know that `defaultProps` fills the prop in.)

**Common mistakes**

- Fetching in `componentWillMount` or the constructor: it runs on the
  server too, and before 16 it was the usual source of double requests.
- No `mounted` flag (or cancellation): leaving the page mid-request logs
  "Can only update a mounted or mounting component".
- Storing the filtered list in state and updating it in
  `componentWillReceiveProps`: compute it in `render` instead.
- `onAdd={(id) => this.add(id)}` or `products={products.filter(...)}`
  written inline: a new function or array each render defeats
  `PureComponent`.
- Mutating the cart object and calling `setState({ cart })`: the
  `PureComponent` list sees the same reference and never updates.
