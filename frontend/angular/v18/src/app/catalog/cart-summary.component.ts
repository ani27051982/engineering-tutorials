/**
 * Presentational component showing the cart's item count, total and Clear
 * button through signal inputs and an output() event.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';

import { MoneyPipe } from '../shared/money.pipe';

/** The cart's count, total and Clear button. Signal inputs in, one output() out. */
@Component({
  selector: 'app-cart-summary',
  standalone: true,
  imports: [MoneyPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="cart" aria-label="Cart">
      <h2>Cart</h2>
      <p>
        Items: <strong data-testid="cart-count">{{ count() }}</strong> ·
        Total: <strong data-testid="cart-total">{{ totalCents() | money }}</strong>
      </p>
      <button type="button" (click)="clear.emit()">Clear cart</button>
    </section>
  `,
})
export class CartSummaryComponent {
  /** Number of items. */
  readonly count = input.required<number>();
  /** Total in cents. */
  readonly totalCents = input.required<number>();
  /** Emits when Clear cart is pressed. */
  readonly clear = output<void>();
}
