/**
 * Standalone catalog page component that combines the product request, a typed
 * filter form and the cart into one view model.
 *
 * @author Animesh Kumar Dubey
 */
import { AsyncPipe, NgFor, NgIf } from '@angular/common';
import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { combineLatest, map, Observable, startWith } from 'rxjs';

import { canAdd, cartCount, cartTotalCents } from '../core/logic/cart';
import { categories, CatalogQuery, DEFAULT_QUERY, filterProducts, Product, SortKey, SORT_OPTIONS } from '../core/logic/catalog';
import { toLoadState } from '../shared/load-state';
import { MoneyPipe } from '../shared/money.pipe';
import { CartStore } from './cart-store.service';
import { ProductService } from './product.service';

/** One product line: the product and whether "Add to cart" is enabled. */
export interface ProductRow {
  product: Product;
  canAdd: boolean;
}

/** Everything the catalogue template renders. */
export interface CatalogView {
  loading: boolean;
  error: boolean;
  /** Every product, needed to add to the cart. */
  products: Product[];
  categories: string[];
  rows: ProductRow[];
  count: number;
  totalCents: number;
}

/**
 * The catalogue page. Three streams feed one view model: the HTTP response
 * (wrapped in a loading/error state), the filter form, and the cart. Using
 * combineLatest + one async pipe means the template never subscribes twice
 * and never sees half-updated data.
 */
@Component({
  selector: 'app-catalog',
  standalone: true,
  imports: [ReactiveFormsModule, NgIf, NgFor, AsyncPipe, MoneyPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Catalog</h1>
    <ng-container *ngIf="view$ | async as view">
      <form class="controls" [formGroup]="filters">
        <span>
          <label for="search">Search</label>
          <input id="search" data-testid="search" type="search" formControlName="search" autocomplete="off" />
        </span>
        <span>
          <label for="category">Category</label>
          <select id="category" data-testid="category" formControlName="category">
            <option value="all">All categories</option>
            <option *ngFor="let c of view.categories" [value]="c">{{ c }}</option>
          </select>
        </span>
        <span>
          <label for="sort">Sort by</label>
          <select id="sort" data-testid="sort" formControlName="sort">
            <option *ngFor="let s of sortOptions" [value]="s.value">{{ s.label }}</option>
          </select>
        </span>
      </form>

      <p *ngIf="view.loading">Loading products…</p>
      <p *ngIf="view.error" role="alert">Could not load products</p>

      <ng-container *ngIf="!view.loading && !view.error">
        <ul class="products" *ngIf="view.rows.length; else empty">
          <li *ngFor="let row of view.rows; trackBy: trackById" data-testid="product">
            <span data-testid="product-name">{{ row.product.name }}</span>
            <span class="muted">{{ row.product.category }}</span>
            <span data-testid="product-price">{{ row.product.priceCents | money }}</span>
            <span *ngIf="row.product.stock === 0" class="muted">Out of stock</span>
            <button
              type="button"
              [disabled]="!row.canAdd"
              (click)="add(view.products, row.product.id)"
              [attr.aria-label]="'Add ' + row.product.name + ' to cart'"
            >Add to cart</button>
          </li>
        </ul>
        <ng-template #empty><p data-testid="no-products">No products match</p></ng-template>
      </ng-container>

      <section class="cart" aria-label="Cart">
        <p>
          Cart: <span data-testid="cart-count">{{ view.count }}</span> items,
          <span data-testid="cart-total">{{ view.totalCents | money }}</span>
        </p>
        <button type="button" (click)="clearCart()">Clear cart</button>
      </section>
    </ng-container>
  `,
})
export class CatalogComponent {
  private readonly cart = inject(CartStore);

  readonly sortOptions = SORT_OPTIONS;
  /**
   * Typed: the compiler knows `sort` is a FormControl<SortKey>,
   * so getRawValue() below is a real CatalogQuery, no annotation needed.
   */
  readonly filters = new FormGroup({
    search: new FormControl(DEFAULT_QUERY.search, { nonNullable: true }),
    category: new FormControl(DEFAULT_QUERY.category, { nonNullable: true }),
    sort: new FormControl<SortKey>(DEFAULT_QUERY.sort, { nonNullable: true }),
  });

  readonly view$: Observable<CatalogView>;

  constructor() {
    const products$ = toLoadState(inject(ProductService).getProducts());
    // `filters.value` is Partial<...> (disabled controls are left out), so read
    // getRawValue() on every change, starting with the current one.
    const query$: Observable<CatalogQuery> = this.filters.valueChanges.pipe(
      startWith(null),
      map(() => this.filters.getRawValue()),
    );

    this.view$ = combineLatest([products$, query$, this.cart.cart$]).pipe(
      map(([load, query, cartState]) => {
        const all = load.data ?? [];
        return {
          loading: load.loading,
          error: load.error,
          products: all,
          categories: categories(all),
          rows: filterProducts(all, query).map((product) => ({
            product,
            canAdd: canAdd(cartState, all, product.id),
          })),
          count: cartCount(cartState),
          totalCents: cartTotalCents(cartState, all),
        };
      }),
    );
  }

  /** Adds one of a product; the button is disabled when it would exceed the stock. */
  add(products: Product[], productId: number): void {
    this.cart.add(products, productId);
  }

  clearCart(): void {
    this.cart.clear();
  }

  trackById(_index: number, row: ProductRow): number {
    return row.product.id;
  }
}
