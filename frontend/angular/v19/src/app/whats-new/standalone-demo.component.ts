/**
 * Demo that calls isStandalone() on several of the app's classes to show they
 * are standalone by default.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, isStandalone, signal } from '@angular/core';

import { MoneyPipe } from '../shared/money.pipe';
import { NoticeComponent } from '../shared/notice.component';
import { AfterRenderEffectDemoComponent } from './after-render-effect-demo.component';

/**
 * Standalone by default (19): none of these classes says `standalone: true`,
 * yet isStandalone() reports true for each. `standalone: false` is now the
 * explicit opt-out for code that still lives in an NgModule.
 */
@Component({
  selector: 'app-standalone-demo',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <button type="button" (click)="check()">Run isStandalone()</button>
    <ul data-testid="standalone-results">
      @for (row of results(); track row.name) {
        <li>{{ row.name }}: {{ row.standalone }}</li>
      }
    </ul>
  `,
})
export class StandaloneDemoComponent {
  readonly results = signal<{ name: string; standalone: boolean }[]>([]);

  /** Asks Angular about a few of this app's classes. */
  check(): void {
    const classes: [string, unknown][] = [
      ['NoticeComponent', NoticeComponent],
      ['MoneyPipe', MoneyPipe],
      ['AfterRenderEffectDemoComponent', AfterRenderEffectDemoComponent],
      ['StandaloneDemoComponent', StandaloneDemoComponent],
    ];
    this.results.set(classes.map(([name, type]) => ({ name, standalone: isStandalone(type as never) })));
  }
}
