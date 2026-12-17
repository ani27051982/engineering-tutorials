/**
 * Demo component showing the min and max validators Angular 12 added for
 * template-driven number inputs.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component } from '@angular/core';

/**
 * Angular 12 added `min` and `max` validator directives for template-driven
 * forms: `<input type="number" min="1" max="5" ngModel>` now validates the
 * range (reactive forms already had Validators.min/max).
 */
@Component({
  selector: 'app-min-max-demo',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="demo" data-testid="whatsnew-demo">
      <h2><code>min</code> / <code>max</code> validators for template-driven forms</h2>
      <p>Type a quantity: the <code>min</code> and <code>max</code> attributes are now real Angular validators.</p>
      <label for="quantity">Quantity (1 to 5)</label>
      <input id="quantity" type="number" name="quantity" min="1" max="5" [(ngModel)]="quantity" #model="ngModel" />
      <p data-testid="minmax-status">
        <span *ngIf="model.hasError('min')">Too small: the minimum is 1</span>
        <span *ngIf="model.hasError('max')">Too large: the maximum is 5</span>
        <span *ngIf="model.valid">Valid quantity</span>
      </p>
    </section>
  `,
})
export class MinMaxDemoComponent {
  quantity: number | null = 3;
}
