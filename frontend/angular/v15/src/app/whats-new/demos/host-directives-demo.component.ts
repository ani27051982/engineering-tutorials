/**
 * Demo of the directive composition API, applying a toggle directive to a
 * favourite button through hostDirectives with renamed inputs and outputs.
 *
 * @author Animesh Kumar Dubey
 */
import { NgFor } from '@angular/common';
import { ChangeDetectionStrategy, Component, Directive, EventEmitter, inject, Input, Output } from '@angular/core';

/**
 * A reusable behaviour: clicking the host toggles `on` and reflects it in
 * aria-pressed. Standalone, so it can be composed into other components.
 */
@Directive({
  selector: '[appToggle]',
  standalone: true,
  host: { '[attr.aria-pressed]': 'on', '(click)': 'toggle()' },
})
export class ToggleDirective {
  @Input() on = false;
  @Output() readonly toggled = new EventEmitter<boolean>();

  toggle(): void {
    this.on = !this.on;
    this.toggled.emit(this.on);
  }
}

/**
 * The directive composition API (Angular 15): `hostDirectives` applies
 * ToggleDirective to every <app-favorite-button> without the user writing
 * `appToggle`, and renames its input and output for this component's API.
 */
@Component({
  selector: 'app-favorite-button',
  standalone: true,
  hostDirectives: [{ directive: ToggleDirective, inputs: ['on: favorite'], outputs: ['toggled: favoriteChange'] }],
  // A real <button> answers Enter and Space by itself; role="button" is only a promise, so keep it here.
  host: {
    role: 'button',
    tabindex: '0',
    class: 'favorite-button',
    '(keydown.enter)': 'toggle.toggle()',
    '(keydown.space)': '$event.preventDefault(); toggle.toggle()',
  },
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `{{ toggle.on ? '★ Saved' : '☆ Save' }}`,
})
export class FavoriteButtonComponent {
  /** The composed directive instance is injectable from its host. */
  readonly toggle = inject(ToggleDirective);
}

/** Shows two composed buttons and logs the renamed output. */
@Component({
  selector: 'app-host-directives-demo',
  standalone: true,
  imports: [FavoriteButtonComponent, NgFor],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="demo" data-testid="whatsnew-demo">
      <h2>Directive composition API (<code>hostDirectives</code>)</h2>
      <p>
        Each button below is a component that has a ToggleDirective composed onto its host. Click one: the
        directive flips <code>aria-pressed</code> and its output arrives as <code>(favoriteChange)</code>.
      </p>
      <app-favorite-button *ngFor="let item of items" [favorite]="false" (favoriteChange)="log(item, $event)"></app-favorite-button>
      <p>Last change: <output data-testid="favorite-log">{{ last }}</output></p>
    </section>
  `,
})
export class HostDirectivesDemoComponent {
  readonly items = ['Kite', 'Clean Code'];
  last = 'none yet';

  log(item: string, saved: boolean): void {
    this.last = `${item} ${saved ? 'saved' : 'removed'}`;
  }
}
