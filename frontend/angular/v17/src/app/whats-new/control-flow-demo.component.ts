/**
 * Demo of the built-in @if, @for with track and @empty, and @switch blocks over
 * a growing list of fruit.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, computed, signal } from '@angular/core';

/** How the demo list is shown. */
export type View = 'list' | 'count' | 'json';

/**
 * Built-in control flow (Angular 17): @if / @else, @for with a required
 * `track` and an @empty block, and @switch. They are part of the template
 * language, so this component imports nothing from @angular/common.
 */
@Component({
  selector: 'app-control-flow-demo',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="toolbar">
      <button type="button" (click)="add()">Add a fruit</button>
      <button type="button" (click)="removeLast()" [disabled]="!items().length">Remove last</button>
      @for (v of views; track v) {
        <button type="button" [attr.aria-pressed]="view() === v" (click)="view.set(v)">{{ v }}</button>
      }
    </div>

    @switch (view()) {
      @case ('list') {
        <ul data-testid="cf-list">
          @for (item of items(); track item.id; let i = $index, last = $last) {
            <li>{{ i + 1 }}. {{ item.name }}@if (last) { (newest)}</li>
          } @empty {
            <li>No fruit yet.</li>
          }
        </ul>
      }
      @case ('count') {
        <p data-testid="cf-count">
          @if (items().length > 2) { Plenty of fruit: {{ items().length }} } @else { Only {{ items().length }} }
        </p>
      }
      @default {
        <pre data-testid="cf-json">{{ names() }}</pre>
      }
    }
  `,
})
export class ControlFlowDemoComponent {
  private static readonly FRUIT = ['apple', 'banana', 'cherry', 'damson', 'elderberry'];
  private nextId = 1;
  readonly views: View[] = ['list', 'count', 'json'];
  readonly view = signal<View>('list');
  readonly items = signal<{ id: number; name: string }[]>([]);
  readonly names = computed(() => JSON.stringify(this.items().map((i) => i.name)));

  /** Appends the next fruit name (cycling through the list). */
  add(): void {
    const id = this.nextId++;
    const name = ControlFlowDemoComponent.FRUIT[(id - 1) % ControlFlowDemoComponent.FRUIT.length];
    this.items.update((list) => [...list, { id, name }]);
  }

  /** Drops the newest item. */
  removeLast(): void {
    this.items.update((list) => list.slice(0, -1));
  }
}
