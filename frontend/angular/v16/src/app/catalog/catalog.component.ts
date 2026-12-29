/**
 * Standalone catalog page that turns the product request and typed filter form
 * into signals with toSignal, reading query parameters as inputs.
 *
 * @author Animesh Kumar Dubey
 */
import { NgFor, NgIf } from '@angular/common';
import { ChangeDetectionStrategy, Component, Input, computed, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { map } from 'rxjs';

import { CatalogQuery, DEFAULT_QUERY, Product, SORT_OPTIONS, SortKey, categories, filterProducts } from '../core/logic/catalog';
import { LoadState, loadingState, toLoadState } from '../shared/load-state';
import { MoneyPipe } from '../shared/money.pipe';
import { CartStore } from './cart-store';
import { CartSummaryComponent } from './cart-summary.component';
import { ProductService } from './product.service';

/**
 * The catalogue: products from HTTP, filtered by a reactive form, plus a cart.
 *
 * Angular 16's RxJS interop does the plumbing: toSignal() turns the HTTP
 * request and the form's valueChanges into signals, and computed() derives
 * the visible list from both. No subscribe(), no async pipe, no manual
 * unsubscribe: toSignal() unsubscribes when the component is destroyed.
 */
@Component({
  selector: 'app-catalog',
  standalone: true,
  imports: [NgFor, NgIf, ReactiveFormsModule, MoneyPipe, CartSummaryComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Catalog</h1>
    <p *ngIf="state().loading">Loading products…</p>
    <p *ngIf="state().error" role="alert">Could not load products</p>

    <ng-container *ngIf="state().data as products">
      <form class="controls" [formGroup]="filters" (submit)="$event.preventDefault()">
        <label>Search <input data-testid="search" type="search" formControlName="search" /></label>
        <label>
          Category
          <select data-testid="category" formControlName="category">
            <option value="all">All categories</option>
            <option *ngFor="let c of categoryList()" [value]="c">{{ c }}</option>
          </select>
        </label>
        <label>
          Sort by
          <select data-testid="sort" formControlName="sort">
            <option *ngFor="let o of sortOptions" [value]="o.value">{{ o.label }}</option>
          </select>
        </label>
      </form>

      <ul class="products" *ngIf="visible().length; else none">
        <li data-testid="product" *ngFor="let p of visible(); trackBy: trackById">
          <span data-testid="product-name">{{ p.name }}</span>
          <span data-testid="product-price">{{ p.priceCents | money }}</span>
          <span *ngIf="p.stock === 0" class="muted">Out of stock</span>
          <button type="button" [disabled]="!cart.canAdd(products, p.id)" (click)="cart.add(products, p.id)">
            Add {{ p.name }} to cart
          </button>
        </li>
      </ul>
      <ng-template #none><p data-testid="no-products">No products match</p></ng-template>

      <app-cart-summary [count]="cart.count()" [totalCents]="cart.totalCents(products)" (clear)="cart.clear()" />
    </ng-container>
  `,
})
export class CatalogComponent {
  readonly cart = inject(CartStore);
  readonly sortOptions = SORT_OPTIONS;

  /** A typed, non-nullable reactive form: getRawValue() is a CatalogQuery. */
  readonly filters = new FormGroup({
    search: new FormControl(DEFAULT_QUERY.search, { nonNullable: true }),
    category: new FormControl(DEFAULT_QUERY.category, { nonNullable: true }),
    sort: new FormControl<SortKey>(DEFAULT_QUERY.sort, { nonNullable: true }),
  });

  /** The request as a signal: loading, then data or error. */
  readonly state = toSignal(toLoadState(inject(ProductService).getProducts()), {
    initialValue: loadingState<Product[]>() as LoadState<Product[]>,
  });

  /** The form's value as a signal. valueChanges does not emit the start value, so pass it as initialValue. */
  private readonly query = toSignal(this.filters.valueChanges.pipe(map(() => this.filters.getRawValue() as CatalogQuery)), {
    initialValue: this.filters.getRawValue() as CatalogQuery,
  });

  /** Distinct categories for the select. */
  readonly categoryList = computed(() => categories(this.state().data ?? []));
  /** Products matching the form, recomputed when the data or the form changes. */
  readonly visible = computed(() => filterProducts(this.state().data ?? [], this.query()));

  /**
   * Router input binding (Angular 16): with withComponentInputBinding(), the
   * query parameter `?category=toys` arrives here as an input. The router
   * sets it to undefined when the parameter is absent, and to an array when it
   * is given twice (`?category=toys&category=books`). No compiler checks what a
   * URL holds, so the setters take only a string.
   */
  @Input() set category(value: string | string[] | undefined) {
    if (typeof value === 'string' && value) this.filters.controls.category.setValue(value);
  }

  /** `?q=code` pre-fills the search box, through the same router input binding. */
  @Input() set q(value: string | string[] | undefined) {
    if (typeof value === 'string' && value) this.filters.controls.search.setValue(value);
  }

  /** trackBy keeps each product's DOM when the list is filtered. */
  trackById(_index: number, product: Product): number {
    return product.id;
  }
}
