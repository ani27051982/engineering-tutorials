/**
 * Catalog page component that filters products through signal-bound ngModel
 * controls, names the loaded list with @let and syncs the URL category.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, computed, effect, inject, input, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';

import { Product, SORT_OPTIONS, SortKey, categories, filterProducts } from '../core/logic/catalog';
import { LoadState, loadingState, toLoadState } from '../shared/load-state';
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
 * The catalogue: products from HTTP, filtered by three signals, plus a cart.
 *
 * The filter state is plain signals bound with `[(ngModel)]="search"`.
 * Without zone.js that matters: a signal write is what tells Angular to
 * render again. `@let` names the loaded product list once in the template.
 */
@Component({
  selector: 'app-catalog',
  standalone: true,
  imports: [FormsModule, MoneyPipe, CartSummaryComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>Catalog</h1>
    @if (state().loading) {
      <p>Loading products…</p>
    } @else if (state().error) {
      <p role="alert">Could not load products</p>
    } @else {
      <!-- @let (18.1, developer preview) names a value once for the rest of the block. -->
      @let products = state().data ?? [];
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
            <button type="button" [disabled]="!cart.canAdd(products, p.id)" (click)="cart.add(products, p.id)">
              Add {{ p.name }} to cart
            </button>
          </li>
        } @empty {
          <li data-testid="no-products">No products match</li>
        }
      </ul>

      <app-cart-summary [count]="cart.count()" [totalCents]="cart.totalCents(products)" (clear)="cart.clear()" />
    }
  `,
})
export class CatalogComponent {
  readonly cart = inject(CartStore);
  readonly sortOptions = SORT_OPTIONS;

  /** `?category=toys`, delivered by router input binding into a signal input. */
  readonly category = input(undefined, { transform: singleValue });

  /** What the user typed. */
  readonly search = signal('');
  /** The category select's value. */
  readonly selectedCategory = signal('all');
  /** The sort select's value. */
  readonly sort = signal<SortKey>('name');

  /** The request as a signal: loading, then data or error. */
  readonly state = toSignal(toLoadState(inject(ProductService).getProducts()), {
    initialValue: loadingState<Product[]>() as LoadState<Product[]>,
  });

  /** Distinct categories for the select. */
  readonly categoryList = computed(() => categories(this.state().data ?? []));
  /** Products matching the filters. */
  readonly visible = computed(() =>
    filterProducts(this.state().data ?? [], {
      search: this.search(),
      category: this.selectedCategory(),
      sort: this.sort(),
    }),
  );

  constructor() {
    // Copy the URL's category into the select whenever the input changes.
    // Writing a signal from an effect needs allowSignalWrites in 17;
    // Angular 19's linkedSignal() expresses this without an effect.
    effect(
      () => {
        const fromUrl = this.category();
        if (fromUrl) this.selectedCategory.set(fromUrl);
      },
      { allowSignalWrites: true },
    );
  }
}
