/**
 * Demo of linkedSignal keeping the chosen delivery option when the country
 * changes if still offered, otherwise picking the first.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, computed, linkedSignal, signal } from '@angular/core';

/** Delivery options per country, cheapest first. */
export const SHIPPING: Record<string, string[]> = {
  UK: ['Royal Mail', 'DPD', 'Courier'],
  US: ['USPS', 'UPS', 'Courier'],
  NZ: ['NZ Post'],
};

/**
 * `linkedSignal()` (new in 19): a writable signal whose value is reset by a
 * computation whenever its source changes. Here the chosen delivery option
 * survives a country change if the new country offers it too, and falls
 * back to the first option otherwise. With signal() + effect() that took
 * two pieces and an extra render.
 */
@Component({
  selector: 'app-linked-signal-demo',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="toolbar">
      @for (c of countries; track c) {
        <button type="button" [attr.aria-pressed]="country() === c" (click)="country.set(c)">{{ c }}</button>
      }
    </div>
    <div class="toolbar">
      @for (o of options(); track o) {
        <button type="button" [attr.aria-pressed]="choice() === o" (click)="choice.set(o)">{{ o }}</button>
      }
    </div>
    <p>Shipping to {{ country() }} with <strong data-testid="linked-choice">{{ choice() }}</strong></p>
  `,
})
export class LinkedSignalDemoComponent {
  readonly countries = Object.keys(SHIPPING);
  readonly country = signal('UK');
  readonly options = computed(() => SHIPPING[this.country()]);
  /** Keeps the previous choice when it is still offered, else the first option. */
  readonly choice = linkedSignal<string[], string>({
    source: this.options,
    computation: (options, previous) => (previous && options.includes(previous.value) ? previous.value : options[0]),
  });
}
