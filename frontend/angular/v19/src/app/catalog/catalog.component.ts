/**
 * Catalog page component that loads products with rxResource, keeps the URL-
 * driven category in a linkedSignal and filters with signals.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, computed, inject, input, linkedSignal, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';

import { SORT_OPTIONS, SortKey, categories, filterProducts } from '../core/logic/catalog';
import { MoneyPipe } from '../shared/money.pipe';
import { CartStore } from './cart-store';
import { CartSummaryComponent } from './cart-summary.component';
import { ProductService } from './product.service';

/**
 * A query parameter as text. The router passes an array when the URL gives it
 * twice (`?category=toys&category=books`); that is ignored, like a missing one.
 */
function singleValue(value: string | string[] | undefined): string | undefined {
  return typeof value === 'string' ? value : undefined;
}

/**
 * The catalogue: products from HTTP, filtered by signals, plus a cart.
 *
 * Angular 19 replaces two pieces of plumbing from v18:
 * - `rxResource()` (experimental) loads the products and exposes
 *   `hasValue()`, `error()` and `value()` signals, so toLoadState() and
 *   toSignal() are gone;
 * - `linkedSignal()` holds the selected category: it resets whenever the
 *   `?category=` input changes and can still be set by the select, which
 *   took an effect() in v17 and v18.
 */
@Component({
  selector: 'app-catalog',
  imports: [FormsModule, MoneyPipe, CartSummaryComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Catalog</h1>
    <!-- Ask for what is there (error, value) rather than for isLoading(): a
         resource can also be "idle" (up to 19.1 each one was, until its loader started). -->
    @if (products.error()) {
      <p role="alert">Could not load products</p>
    } @else if (products.hasValue()) {
      @let list = products.value();
      <div class="controls" role="search">
        <label>Search <input data-testid="search" type="search" [(ngModel)]="search" /></label>
        <label>
          Category
          <select data-testid="category" [(ngModel)]="selectedCategory">
            <option value="all">All categories</option>
            @for (c of categoryList(); track c) {
              <option [value]="c">{{ c }}</option>
            }
          </select>
        </label>
        <label>
          Sort by
          <select data-testid="sort" [(ngModel)]="sort">
            @for (o of sortOptions; track o.value) {
              <option [value]="o.value">{{ o.label }}</option>
            }
          </select>
        </label>
      </div>

      <ul class="products">
        @for (p of visible(); track p.id) {
          <li data-testid="product">
            <span data-testid="product-name">{{ p.name }}</span>
            <span data-testid="product-price">{{ p.priceCents | money }}</span>
            @if (p.stock === 0) {
              <span class="muted">Out of stock</span>
            }
            <button type="button" [disabled]="!cart.canAdd(list, p.id)" (click)="cart.add(list, p.id)">
              Add {{ p.name }} to cart
            </button>
          </li>
        } @empty {
          <li data-testid="no-products">No products match</li>
        }
      </ul>

      <app-cart-summary [count]="cart.count()" [totalCents]="cart.totalCents(list)" (clear)="cart.clear()" />
    } @else {
      <p>Loading products…</p>
    }
  `,
})
export class CatalogComponent {
  readonly cart = inject(CartStore);
  readonly sortOptions = SORT_OPTIONS;
  private readonly productService = inject(ProductService);

  /** `?category=toys`, delivered by router input binding. */
  readonly category = input(undefined, { transform: singleValue });

  /** The product request. With no `request` option it loads once; `products.reload()` would fetch again. */
  readonly products = rxResource({ loader: () => this.productService.getProducts() });

  /** What the user typed. */
  readonly search = signal('');
  /**
   * The category select. Starts from (and resets to) the URL's category;
   * the select can still overwrite it, because a linkedSignal is writable.
   */
  readonly selectedCategory = linkedSignal(() => this.category() || 'all');
  /** The sort select's value. */
  readonly sort = signal<SortKey>('name');

  /** Distinct categories for the select. */
  readonly categoryList = computed(() => categories(this.products.value() ?? []));
  /** Products matching the filters. */
  readonly visible = computed(() =>
    filterProducts(this.products.value() ?? [], {
      search: this.search(),
      category: this.selectedCategory(),
      sort: this.sort(),
    }),
  );
}
