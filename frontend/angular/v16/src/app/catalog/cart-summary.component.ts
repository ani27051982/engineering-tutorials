/**
 * Presentational component showing the cart's item count, total and Clear
 * button, with required inputs and one output event.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, EventEmitter, Input, Output } from '@angular/core';

import { MoneyPipe } from '../shared/money.pipe';

/** The cart's count, total and Clear button. Purely presentational: inputs in, one event out. */
@Component({
  selector: 'app-cart-summary',
  standalone: true,
  imports: [MoneyPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="cart" aria-label="Cart">
      <h2>Cart</h2>
      <p>
        Items: <strong data-testid="cart-count">{{ count }}</strong> ·
        Total: <strong data-testid="cart-total">{{ totalCents | money }}</strong>
      </p>
      <button type="button" (click)="clear.emit()">Clear cart</button>
    </section>
  `,
})
export class CartSummaryComponent {
  /** Number of items. */
  @Input({ required: true }) count!: number;
  /** Total in cents. */
  @Input({ required: true }) totalCents!: number;
  /** Emits when Clear cart is pressed. */
  @Output() readonly clear = new EventEmitter<void>();
}
