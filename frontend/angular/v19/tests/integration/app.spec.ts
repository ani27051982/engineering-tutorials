/**
 * Integration: the real app config (router, lazy routes, guard, HttpClient
 * with its interceptor) running in jsdom. Only the network is replaced, at
 * the very edge, by HttpTestingController. These follow the same journeys as
 * the shared Playwright suite in frontend/e2e.
 *
 * @author Animesh Kumar Dubey
 */
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import { AppComponent } from '../../src/app/app.component';
import { appConfig } from '../../src/app/app.config';
import { SESSION_KEY } from '../../src/app/auth/auth.service';
import { PRODUCTS_URL } from '../../src/app/catalog/product.service';
import { ORDERS_URL } from '../../src/app/dashboard/order.service';
import {
  button,
  byLabel,
  byTestId,
  choose,
  demoOrders,
  demoProducts,
  heading,
  link,
  settle,
  submit,
  textsByTestId,
  typeInto,
} from '../helpers';

function configure(): HttpTestingController {
  TestBed.configureTestingModule({ providers: [...appConfig.providers, provideHttpClientTesting()] });
  return TestBed.inject(HttpTestingController);
}

describe('the app with its router', () => {
  let http: HttpTestingController;

  beforeEach(() => {
    http = configure();
  });

  afterEach(() => http.verify());

  it('the nav reaches every lesson, client-side', async () => {
    const fixture = TestBed.createComponent(AppComponent);
    const router = TestBed.inject(Router);
    // Outside a test the first navigation starts inside Angular's zone; do the same here.
    await fixture.ngZone!.run(() => router.navigateByUrl('/'));
    await settle(fixture);
    const root: HTMLElement = fixture.nativeElement;
    const nav = root.querySelector('nav')!;
    expect(heading(root)).toBe('Angular 19 tutorial');

    const pages: [string, string, string][] = [
      ['Todos', '/todos', 'Todos'],
      ['Catalog', '/catalog', 'Catalog'],
      ['Sign in', '/login', 'Sign in'],
      ["What's new", '/whats-new', "What's new in Angular 19"],
      ['Home', '/', 'Angular 19 tutorial'],
    ];
    for (const [name, path, title] of pages) {
      link(nav, name).click();
      await settle(fixture);
      if (path === '/catalog') {
        http.expectOne(PRODUCTS_URL).flush(demoProducts());
        await settle(fixture);
      }
      expect(router.url).toBe(path);
      expect(heading(root)).toBe(title);
    }
  });

  it('unknown URLs fall back to the home page', async () => {
    const harness = await RouterTestingHarness.create('/no/such/page');
    expect(TestBed.inject(Router).url).toBe('/');
    expect(heading(harness.routeNativeElement!)).toBe('Angular 19 tutorial');
  });

  it('todos: add, reject blank, toggle, filter, clear and delete', async () => {
    const harness = await RouterTestingHarness.create('/todos');
    const root = harness.routeNativeElement!;
    const add = async (title: string) => {
      typeInto(byTestId<HTMLInputElement>(root, 'todo-input')!, title);
      harness.detectChanges();
      submit(root.querySelector('form')!);
      await settle(harness.fixture);
    };
    await add('   ');
    expect(root.querySelector('[role="alert"]')?.textContent).toBe('Title is required');
    for (const t of ['a', 'b', 'c', 'drop']) await add(t);
    expect(root.querySelector('[role="alert"]')).toBeNull();
    expect(byTestId<HTMLInputElement>(root, 'todo-input')!.value).toBe('');

    button(root, 'Delete drop').click();
    (root.querySelector('input[aria-label="Toggle b"]') as HTMLInputElement).click();
    await settle(harness.fixture);
    expect(root.querySelectorAll('[data-testid="todo-item"]')[1].classList.contains('done')).toBe(true);
    expect(byTestId(root, 'todo-remaining')?.textContent).toBe('2 items left');

    button(root, 'Completed').click();
    await settle(harness.fixture);
    expect(textsByTestId(root, 'todo-title')).toEqual(['b']);
    button(root, 'All').click();
    button(root, 'Clear completed').click();
    await settle(harness.fixture);
    expect(textsByTestId(root, 'todo-title')).toEqual(['a', 'c']);
  });

  it('catalog: loads through HttpClient, filters, and fills the cart within stock', async () => {
    const harness = await RouterTestingHarness.create('/catalog');
    const root = harness.routeNativeElement!;
    expect(root.textContent).toContain('Loading products…');
    const request = http.expectOne(PRODUCTS_URL);
    expect(request.request.method).toBe('GET');
    request.flush(demoProducts());
    await settle(harness.fixture);
    expect(root.querySelectorAll('[data-testid="product"]')).toHaveLength(12);

    button(root, 'Add Clean Code to cart').click();
    button(root, 'Add Clean Code to cart').click();
    button(root, 'Add USB-C Hub to cart').click();
    button(root, 'Add Building Blocks Set to cart').click();
    await settle(harness.fixture);
    expect(byTestId(root, 'cart-count')?.textContent).toBe('4');
    expect(byTestId(root, 'cart-total')?.textContent).toBe('$145.96');
    expect(button(root, 'Add Building Blocks Set to cart').disabled).toBe(true);

    choose(byTestId<HTMLSelectElement>(root, 'category')!, 'toys');
    choose(byTestId<HTMLSelectElement>(root, 'sort')!, 'price-desc');
    await settle(harness.fixture);
    expect(textsByTestId(root, 'product-name')).toEqual(['Building Blocks Set', 'Kite', 'Wooden Puzzle']);

    button(root, 'Clear cart').click();
    await settle(harness.fixture);
    expect(byTestId(root, 'cart-total')?.textContent).toBe('$0.00');
    expect(button(root, 'Add Building Blocks Set to cart').disabled).toBe(false);
  });

  it('catalog: ?category= in the URL reaches the component input', async () => {
    const harness = await RouterTestingHarness.create('/catalog?category=kitchen');
    http.expectOne(PRODUCTS_URL).flush(demoProducts());
    await settle(harness.fixture);
    const root = harness.routeNativeElement!;
    expect(byTestId<HTMLSelectElement>(root, 'category')!.value).toBe('kitchen');
    expect(textsByTestId(root, 'product-name')).toEqual(['Cast Iron Skillet', "Chef's Knife", 'Pour-Over Coffee Set']);
  });

  it('the /shop/:category redirect function lands on the filtered catalogue', async () => {
    const harness = await RouterTestingHarness.create('/shop/toys');
    expect(TestBed.inject(Router).url).toBe('/catalog?category=toys');
    http.expectOne(PRODUCTS_URL).flush(demoProducts());
    await settle(harness.fixture);
    expect(textsByTestId(harness.routeNativeElement!, 'product-name')).toEqual(['Building Blocks Set', 'Kite', 'Wooden Puzzle']);
  });

  it('catalog: a parameter given twice (an array) is ignored', async () => {
    const harness = await RouterTestingHarness.create('/catalog?category=toys&category=books');
    http.expectOne(PRODUCTS_URL).flush(demoProducts());
    await settle(harness.fixture);
    expect(byTestId<HTMLSelectElement>(harness.routeNativeElement!, 'category')!.value).toBe('all');
    expect(harness.routeNativeElement!.querySelectorAll('[data-testid="product"]')).toHaveLength(12);
  });

  it('the dashboard redirects to /login when signed out', async () => {
    const harness = await RouterTestingHarness.create('/dashboard');
    expect(TestBed.inject(Router).url).toBe('/login');
    expect(heading(harness.routeNativeElement!)).toBe('Sign in');
  });

  it('signs in, shows the dashboard and signs out', async () => {
    const harness = await RouterTestingHarness.create('/login');
    const root = () => harness.routeNativeElement!;
    typeInto(byLabel(root(), 'Email'), '  DEMO@example.com ');
    typeInto(byLabel(root(), 'Password'), 'Passw0rd!');
    button(root(), 'Sign in').click();
    await settle(harness.fixture);

    expect(TestBed.inject(Router).url).toBe('/dashboard');
    http.expectOne(ORDERS_URL).flush(demoOrders());
    await settle(harness.fixture);
    expect(byTestId(root(), 'welcome')?.textContent).toBe('Welcome, Demo User');
    expect(byTestId(root(), 'stat-revenue')?.textContent).toBe('$1,080.82');
    expect(root().querySelectorAll('[data-testid="category-row"]')).toHaveLength(4);
    expect(sessionStorage.getItem(SESSION_KEY)).toContain('Demo User');

    button(root(), 'Sign out').click();
    await settle(harness.fixture);
    expect(TestBed.inject(Router).url).toBe('/login');
    expect(sessionStorage.getItem(SESSION_KEY)).toBeNull();
    await harness.navigateByUrl('/dashboard');
    expect(TestBed.inject(Router).url).toBe('/login');
  });

  it('wrong credentials stay on /login with an alert', async () => {
    const harness = await RouterTestingHarness.create('/login');
    const root = harness.routeNativeElement!;
    typeInto(byLabel(root, 'Email'), 'demo@example.com');
    typeInto(byLabel(root, 'Password'), 'WrongPass1');
    button(root, 'Sign in').click();
    await settle(harness.fixture);
    expect(root.querySelector('[role="alert"]')?.textContent).toBe('Invalid email or password');
    expect(TestBed.inject(Router).url).toBe('/login');
  });
});

describe('a reload', () => {
  it('keeps the user signed in through sessionStorage', async () => {
    // Simulates the page after a reload: storage survives, the app starts fresh.
    sessionStorage.setItem(SESSION_KEY, JSON.stringify({ email: 'demo@example.com', name: 'Demo User' }));
    const http = configure();
    const harness = await RouterTestingHarness.create('/dashboard');
    http.expectOne(ORDERS_URL).flush(demoOrders());
    await settle(harness.fixture);
    expect(TestBed.inject(Router).url).toBe('/dashboard');
    expect(byTestId(harness.routeNativeElement!, 'welcome')?.textContent).toBe('Welcome, Demo User');
    http.verify();
  });
});
