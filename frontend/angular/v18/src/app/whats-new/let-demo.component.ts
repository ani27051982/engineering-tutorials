/**
 * Demo of @let template variables computing a subtotal, member discount and
 * total from quantity and membership signals.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';

import { MoneyPipe } from '../shared/money.pipe';

/**
 * `@let` (18.1, developer preview) declares a read-only template variable.
 * Each one is re-evaluated on every render, so `@let total = ...` always
 * matches its inputs, and later lines can build on earlier ones.
 */
@Component({
  selector: 'app-let-demo',
  standalone: true,
  imports: [FormsModule, MoneyPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <label>Quantity <input data-testid="let-qty" type="number" min="0" [(ngModel)]="qty" /></label>
    <label><input type="checkbox" data-testid="let-member" [(ngModel)]="member" /> member (10% off)</label>
    @let unitCents = 2000;
    @let subtotal = unitCents * qty();
    @let discount = member() ? subtotal / 10 : 0;
    <p>
      {{ qty() }} × {{ unitCents | money }} = {{ subtotal | money }} − {{ discount | money }} =
      <strong data-testid="let-total">{{ subtotal - discount | money }}</strong>
    </p>
  `,
})
export class LetDemoComponent {
  readonly qty = signal(2);
  readonly member = signal(false);
}
