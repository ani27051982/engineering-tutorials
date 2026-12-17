# Contract: the shared lesson logic

Every Angular, React, Next.js and NestJS project implements this logic in
TypeScript, as pure functions with no framework imports, in files with these
names (the folder differs per framework, see each project's README):

| File | Exports |
|---|---|
| `money.ts` | `formatCents(cents: number): string` |
| `todos.ts` | `Todo`, `TodoState`, `TodoFilter`, `initialTodoState()`, `addTodo`, `toggleTodo`, `renameTodo`, `removeTodo`, `clearCompleted`, `visibleTodos`, `remainingCount`, `remainingLabel`, `validateTitle` |
| `catalog.ts` | `Product`, `SortKey`, `CatalogQuery`, `filterProducts`, `categories` |
| `cart.ts` | `CartLine`, `CartState`, `initialCart()`, `addToCart`, `removeFromCart`, `clearCart`, `canAdd`, `cartCount`, `cartTotalCents` |
| `auth.ts` | `User`, `LoginErrors`, `validateLogin`, `authenticate` |
| `dashboard.ts` | `Order`, `DashboardStats`, `computeStats` |

State is never mutated: every "mutator" returns a new state object. Errors
are thrown as `Error` with the message given below (the UI shows that
message). The Python reference is `frontend/tools/reference.py`; the golden
cases are in `frontend/fixtures/regression/`. **When this page and a fixture
disagree, the fixture wins.**

## Money (`money.json`)

`formatCents(123456)` → `"$1,234.56"`; `formatCents(5)` → `"$0.05"`;
negative values get a leading minus: `formatCents(-5)` → `"-$0.05"`.
Thousands separators are commas. Do not use `Intl` or `toLocaleString`:
their output depends on the runtime's locale data, and the tests must give
the same answer everywhere.

## Todos (`todos.json`)

```ts
interface Todo { id: number; title: string; done: boolean }
interface TodoState { todos: Todo[]; nextId: number }   // nextId starts at 1
type TodoFilter = 'all' | 'active' | 'completed'
```

* `validateTitle(title)`: trims; blank → `Error('Title is required')`;
  more than 100 characters after trimming →
  `Error('Title must be 100 characters or fewer')`; returns the trimmed title.
* `addTodo(state, title)` appends `{id: nextId, title, done: false}` and
  increments `nextId`. Ids are never reused, even after a remove.
* `toggleTodo(state, id)`, `renameTodo(state, id, title)`,
  `removeTodo(state, id)`: unknown id → `Error('No todo with id <id>')`.
  `renameTodo` validates the title like `addTodo`.
* `clearCompleted(state)` removes every done todo.
* `visibleTodos(state, filter)`: `all`, `active` (not done) or `completed`
  (done), in insertion order. Any other filter → `Error('Unknown filter <f>')`.
* `remainingCount(state)` counts todos that are not done;
  `remainingLabel(state)` is `"1 item left"` or `"<n> items left"`.

Fixture scripts are `[op, ...args]` lists applied to one fresh state. Results:
`add` → the new todo's id; `toggle` → the todo's new `done`; `rename`,
`remove` → `null`; `clear_completed` → how many were removed; `visible` → the
list of titles; `remaining` → number; `remaining_label` → string;
`"error"` → the call throws and the state stays as it was.

## Catalogue (`catalog.json`)

```ts
interface Product { id: number; name: string; category: string; priceCents: number; stock: number; rating: number }
type SortKey = 'name' | 'price-asc' | 'price-desc'
interface CatalogQuery { search: string; category: string; sort: SortKey }   // category 'all' = every category
```

`filterProducts(products, query)`:

1. keep products whose name contains `search.trim()`, ignoring case;
2. if `category` is not `'all'`, keep exact matches (an unknown category
   matches nothing, it is not an error);
3. sort. `name`: by `name.toLowerCase()` with plain `<` comparison (not
   `localeCompare`). `price-asc` / `price-desc`: by `priceCents`, ties by
   the lower-cased name A to Z.
4. any other sort → `Error('Unknown sort <sort>')`.

`categories(products)` is the sorted list of distinct categories. The
fixture gives the expected product ids in order, or `"error"`.

## Cart (`cart.json`)

```ts
interface CartLine { productId: number; qty: number }
interface CartState { lines: CartLine[] }   // in the order products were first added
```

* `addToCart(cart, products, productId)`: unknown id →
  `Error('Unknown product')`; adding past the product's `stock` →
  `Error('Not enough stock')` (a product with stock 0 can never be added).
* `removeFromCart(cart, productId)`: decrements; a line that reaches 0 is
  dropped; a product not in the cart → `Error('Not in cart')`.
* `clearCart()`, `cartCount(cart)` (sum of quantities),
  `cartTotalCents(cart, products)`, `canAdd(cart, products, productId)`
  (false for an unknown product or when the cart already holds all the stock).

Script results: `add` / `remove` → the product's new quantity; `clear` →
`null`; `count`, `total` → numbers; `can_add` → boolean; `snapshot` →
`[[productId, qty], ...]` in line order.

## Login (`validation.json`, `auth.json`)

`validateLogin({email, password})` returns `{email: string | null,
password: string | null}`:

| Field | Rule (first that fails wins) | Message |
|---|---|---|
| email | blank after trimming | `Email is required` |
| email | trimmed value does not match `^[^\s@]+@[^\s@]+\.[^\s@]+$` | `Enter a valid email` |
| password | empty string (spaces count as characters) | `Password is required` |
| password | fewer than 8 characters | `Password must be at least 8 characters` |

`authenticate(users, email, password)` returns `{email, name}` of the user
whose email equals `email.trim()` ignoring case and whose password matches
exactly, or `null`.

## Dashboard (`dashboard.json`)

```ts
interface Order { id: number; customer: string; category: string; totalCents: number; status: 'paid' | 'refunded' | 'pending'; createdAt: string }
interface DashboardStats {
  revenueCents: number; paidCount: number; averageOrderCents: number;
  refundedCount: number; pendingCount: number; topCategory: string | null;
  revenueByCategory: { category: string; revenueCents: number }[];
}
```

Only `paid` orders count towards revenue. `averageOrderCents` is
`Math.floor(revenue / paidCount)`, or 0 when nothing is paid.
`revenueByCategory` lists categories with at least one paid order, highest
revenue first, ties by name A to Z; `topCategory` is its first entry or
`null`.
