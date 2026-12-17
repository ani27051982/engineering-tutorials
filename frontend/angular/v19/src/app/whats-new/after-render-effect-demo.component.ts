/**
 * Demo using afterRenderEffect and a viewChild signal query to focus the
 * nickname input once it renders in edit mode.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, ElementRef, afterRenderEffect, signal, viewChild } from '@angular/core';

/**
 * `afterRenderEffect()` (new in 19, experimental): an effect that runs after
 * Angular has updated the DOM, and only when a signal it read changed. It is
 * the place for DOM work such as focusing, measuring or scrolling, which a
 * plain effect() might run before the element exists. `viewChild()` (a
 * signal query, stable in 19) finds the input.
 */
@Component({
  selector: 'app-after-render-effect-demo',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (editing()) {
      <label>Nickname <input #field data-testid="are-input" [value]="name()" (input)="name.set(field.value)" /></label>
      <button type="button" (click)="editing.set(false)">Done</button>
    } @else {
      <span data-testid="are-name">{{ name() }}</span>
      <button type="button" (click)="editing.set(true)">Edit</button>
    }
    <p class="muted">Focused {{ focusCount() }} time(s) by afterRenderEffect.</p>
  `,
})
export class AfterRenderEffectDemoComponent {
  readonly editing = signal(false);
  readonly name = signal('Ada');
  readonly focusCount = signal(0);
  private readonly field = viewChild<ElementRef<HTMLInputElement>>('field');

  constructor() {
    afterRenderEffect(() => {
      // Reads editing() and field(), so it runs again when either changes;
      // by then the @if has rendered the input.
      const input = this.field();
      if (this.editing() && input) {
        input.nativeElement.focus();
        this.focusCount.update((n) => n + 1);
      }
    });
  }
}
