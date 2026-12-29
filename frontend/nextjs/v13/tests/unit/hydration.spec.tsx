/**
 * @jest-environment node
 *
 * What the server sends before JavaScript runs: interactive controls are
 * disabled in the HTML, and become enabled once React hydrates (see
 * layout/useHydrated.ts and the jsdom tests, where effects have run).
 *
 * @author Animesh Kumar Dubey
 */
import { renderToString } from 'react-dom/server';
import { LoginForm } from '@/auth/LoginForm';
import { CatalogView } from '@/catalog/CatalogView';
import { TodoApp } from '@/todos/TodoApp';

const products = [{ id: 1, name: 'Kite', category: 'toys', priceCents: 1999, stock: 3, rating: 42 }];

describe('server HTML before hydration', () => {
  it('renders the todo input and Add button disabled', () => {
    const html = renderToString(<TodoApp />);
    expect(html).toMatch(/<input[^>]*data-testid="todo-input"[^>]*disabled=""/);
    expect(html).toMatch(/<button type="submit" disabled="">Add<\/button>/);
  });

  it('renders the catalogue controls and cart buttons disabled, but the products visible', () => {
    const html = renderToString(<CatalogView products={products} />);
    expect(html).toContain('data-testid="product-name">Kite<');
    expect(html).toMatch(/data-testid="search"[^>]*disabled=""/);
    expect(html).toMatch(/aria-label="Add Kite to cart" disabled=""/);
  });

  it('renders the sign-in fields disabled, so nothing typed before hydration gets lost', () => {
    const html = renderToString(<LoginForm />);
    expect(html).toMatch(/<input[^>]*id="login-email"[^>]*disabled=""/);
    expect(html).toMatch(/<input[^>]*id="login-password"[^>]*disabled=""/);
    expect(html).toMatch(/<button type="submit" disabled="">Sign in<\/button>/);
  });
});
