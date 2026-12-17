/**
 * Regression suite: replays every golden case in frontend/fixtures/regression
 * through this project's copy of the shared logic. The same file runs in all
 * Angular, React, Next.js and NestJS projects, so a behaviour change in any one
 * of them fails here.
 *
 * Generated from frontend/shared/tests: edit it there and run `make sync`.
 *
 * @author Animesh Kumar Dubey
 */
import { formatCents } from '../../src/app/core/logic/money';
import {
  TodoFilter,
  TodoState,
  addTodo,
  clearCompleted,
  initialTodoState,
  remainingCount,
  remainingLabel,
  removeTodo,
  renameTodo,
  toggleTodo,
  visibleTodos,
} from '../../src/app/core/logic/todos';
import { CatalogQuery, Product, categories, filterProducts } from '../../src/app/core/logic/catalog';
import { CartState, addToCart, canAdd, cartCount, cartTotalCents, clearCart, initialCart, removeFromCart } from '../../src/app/core/logic/cart';
import { Account, authenticate, validateLogin } from '../../src/app/core/logic/auth';
import { Order, computeStats } from '../../src/app/core/logic/dashboard';
import { ERROR, loadFixture, orError } from './fixtures';

type Op = [string, ...any[]];
interface Script { name: string; ops: Op[]; expected: unknown[] }

describe('regression: money', () => {
  const cases = loadFixture<{ format_cents: { name: string; cents: number; expected: string }[] }>('money').format_cents;
  for (const c of cases) {
    it(c.name, () => expect(formatCents(c.cents)).toBe(c.expected));
  }
});

describe('regression: todos', () => {
  const scripts = loadFixture<{ scripts: Script[] }>('todos').scripts;
  for (const script of scripts) {
    it(script.name, () => {
      let state: TodoState = initialTodoState();
      const results = script.ops.map(([op, ...args]) =>
        orError((): unknown => {
          switch (op) {
            case 'add':
              state = addTodo(state, args[0]);
              return state.todos[state.todos.length - 1].id;
            case 'toggle':
              state = toggleTodo(state, args[0]);
              return state.todos.find((t) => t.id === args[0])!.done;
            case 'rename':
              state = renameTodo(state, args[0], args[1]);
              return null;
            case 'remove':
              state = removeTodo(state, args[0]);
              return null;
            case 'clear_completed': {
              const before = state.todos.length;
              state = clearCompleted(state);
              return before - state.todos.length;
            }
            case 'visible':
              return visibleTodos(state, args[0] as TodoFilter).map((t) => t.title);
            case 'remaining':
              return remainingCount(state);
            case 'remaining_label':
              return remainingLabel(state);
            default:
              throw new Error(`fixture uses unknown op ${op}`);
          }
        }),
      );
      expect(results).toEqual(script.expected);
    });
  }
});

describe('regression: catalog', () => {
  const fixture = loadFixture<{
    products: Product[];
    categories: string[];
    queries: { name: string; query: CatalogQuery; expectedIds: number[] | typeof ERROR }[];
  }>('catalog');

  it('categories', () => expect(categories(fixture.products)).toEqual(fixture.categories));
  for (const c of fixture.queries) {
    it(c.name, () => {
      const ids = orError(() => filterProducts(fixture.products, c.query).map((p) => p.id));
      expect(ids).toEqual(c.expectedIds);
    });
  }
});

describe('regression: cart', () => {
  const fixture = loadFixture<{ products: Product[]; scripts: Script[] }>('cart');
  const qty = (cart: CartState, id: number) => {
    const line = cart.lines.find((l) => l.productId === id);
    return line ? line.qty : 0;
  };
  for (const script of fixture.scripts) {
    it(script.name, () => {
      const products = fixture.products;
      let cart: CartState = initialCart();
      const results = script.ops.map(([op, ...args]) =>
        orError((): unknown => {
          switch (op) {
            case 'add':
              cart = addToCart(cart, products, args[0]);
              return qty(cart, args[0]);
            case 'remove':
              cart = removeFromCart(cart, args[0]);
              return qty(cart, args[0]);
            case 'clear':
              cart = clearCart();
              return null;
            case 'count':
              return cartCount(cart);
            case 'total':
              return cartTotalCents(cart, products);
            case 'can_add':
              return canAdd(cart, products, args[0]);
            case 'snapshot':
              return cart.lines.map((l) => [l.productId, l.qty]);
            default:
              throw new Error(`fixture uses unknown op ${op}`);
          }
        }),
      );
      expect(results).toEqual(script.expected);
    });
  }
});

describe('regression: login validation', () => {
  const cases = loadFixture<{ validate_login: { name: string; email: string; password: string; expected: unknown }[] }>(
    'validation',
  ).validate_login;
  for (const c of cases) {
    it(c.name, () => expect(validateLogin({ email: c.email, password: c.password })).toEqual(c.expected));
  }
});

describe('regression: authenticate', () => {
  const fixture = loadFixture<{
    users: Account[];
    cases: { name: string; email: string; password: string; expected: unknown }[];
  }>('auth');
  for (const c of fixture.cases) {
    it(c.name, () => expect(authenticate(fixture.users, c.email, c.password)).toEqual(c.expected));
  }
});

describe('regression: dashboard', () => {
  const cases = loadFixture<{ compute_stats: { name: string; orders: Order[]; expected: unknown }[] }>('dashboard')
    .compute_stats;
  for (const c of cases) {
    it(c.name, () => expect(computeStats(c.orders)).toEqual(c.expected));
  }

  // Named regression: a sort that compares categories with localeCompare puts
  // "books" and "toys" in a different order on some ICU builds when their
  // revenue ties. The contract says plain A-to-Z.
  it('category ties break A to Z regardless of input order', () => {
    const order = (id: number, category: string): Order => ({
      id, customer: 'x', category, totalCents: 100, status: 'paid', createdAt: '2026-01-01',
    });
    const stats = computeStats([order(1, 'toys'), order(2, 'books'), order(3, 'kitchen')]);
    expect(stats.revenueByCategory.map((r) => r.category)).toEqual(['books', 'kitchen', 'toys']);
  });
});
