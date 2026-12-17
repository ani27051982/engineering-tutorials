# Contract: what every frontend app shows

Every Angular, React and Next.js app builds the same five screens, so one
Playwright suite (`frontend/e2e`) can test all of them and a learner can open
the same screen in two versions and compare the code. The selectors below are
the contract; styling is free.

## Routes and navigation

| Path | Screen | `<h1>` |
|---|---|---|
| `/` | Home: one line per lesson with a link to it | `<Framework> <major> tutorial` (e.g. `Angular 17 tutorial`) |
| `/todos` | Todo list | `Todos` |
| `/catalog` | Product catalogue with a cart | `Catalog` |
| `/login` | Sign-in form | `Sign in` |
| `/dashboard` | Signed-in dashboard (protected) | `Dashboard` |
| `/whats-new` | What this version added, with a live demo | `What's new in <Framework> <major>` |

Every page has a `<nav>` with links named exactly `Home`, `Todos`,
`Catalog`, `Sign in`, `Dashboard` and `What's new`.
Navigation between pages is client-side (no full reload) except where a
framework's own idiom says otherwise (Next.js server redirects).

## Todos (`/todos`)

* A `<form>` with a text input `data-testid="todo-input"`
  (`aria-label="New todo"`, placeholder `What needs doing?`) and a submit
  button named `Add`. Pressing Enter submits.
* An invalid title shows the `validateTitle` message in an element with
  `role="alert"` and adds nothing; a valid add clears the input and the alert.
* Each todo is an `<li data-testid="todo-item">` holding a checkbox
  (`aria-label="Toggle <title>"`), the title in
  `<span data-testid="todo-title">`, and a button named `Delete <title>`.
  A done todo's `<li>` has the class `done`.
* Filter buttons named `All`, `Active`, `Completed`; the selected one has
  `aria-pressed="true"`.
* `data-testid="todo-remaining"` shows `remainingLabel` (`2 items left`).
* A `Clear completed` button.
* State lives in memory: a reload starts empty.

## Catalogue (`/catalog`)

* Products come from `GET /api/products.json` (Angular, React) or the
  framework's own server data path (Next.js). While loading, show
  `Loading products…`; on failure show `Could not load products` with
  `role="alert"`.
* Controls: `data-testid="search"` (text, label `Search`),
  `data-testid="category"` (`<select>`, label `Category`, first option value
  `all` with text `All categories`, then one option per category),
  `data-testid="sort"` (`<select>`, label `Sort by`, option values `name`,
  `price-asc`, `price-desc`, texts `Name`, `Price: low to high`,
  `Price: high to low`).
* The product list shows `filterProducts(...)` as
  `<li data-testid="product">` items with `data-testid="product-name"`,
  `data-testid="product-price"` (`formatCents`) and a button named
  `Add <name> to cart`, disabled when `canAdd` is false. A product with stock
  0 also shows the text `Out of stock`.
* No matches: `data-testid="no-products"` with `No products match`.
* Cart summary: `data-testid="cart-count"` (the number only),
  `data-testid="cart-total"` (`formatCents`), and a `Clear cart` button.

## Sign in (`/login`)

* Inputs labelled `Email` (type email) and `Password` (type password), and
  a submit button named `Sign in`. Use `noValidate` on the form: the app
  validates, not the browser.
* On submit, `validateLogin` errors appear in `data-testid="email-error"`
  and `data-testid="password-error"` (render nothing when valid).
* Valid but wrong credentials: `role="alert"` with
  `Invalid email or password`.
* Success: go to `/dashboard`. The demo account is `demo@example.com` /
  `Passw0rd!` (Demo User).
* The signed-in user is kept in `sessionStorage` under `tutorial.user`
  (Angular, React) or a cookie (Next.js), so a reload stays signed in.

## Dashboard (`/dashboard`)

* Signed out: visiting `/dashboard` sends you to `/login`.
* `data-testid="welcome"`: `Welcome, Demo User`.
* Orders come from `GET /api/orders.json` (or the server, in Next.js);
  stats are `computeStats(orders)`:
  `data-testid="stat-revenue"` (`formatCents(revenueCents)`),
  `data-testid="stat-orders"` (`paidCount`),
  `data-testid="stat-average"` (`formatCents(averageOrderCents)`),
  `data-testid="stat-top-category"` (`topCategory`, or `None`).
* A table with one `<tr data-testid="category-row">` per
  `revenueByCategory` entry: category, then formatted revenue.
* A `Sign out` button clears the session and goes to `/login`.

## What's new (`/whats-new`)

The headline features of this exact version, each with a short explanation
and a small working demo inside `data-testid="whatsnew-demo"`. The demos are
covered by the project's own unit tests; the shared e2e suite only checks
that the page renders its heading and demo.
