/**
 * Standalone What's new page for Angular 14 that hosts the typed forms,
 * standalone and page title demos and lists other changes.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, VERSION } from '@angular/core';

import { PageTitleDemoComponent } from './demos/page-title-demo.component';
import { StandaloneDemoComponent } from './demos/standalone-demo.component';
import { TypedFormsDemoComponent } from './demos/typed-forms-demo.component';

/**
 * Angular 14 (June 2022) at a glance. This page is a standalone component:
 * it imports the three demos itself and the router loads it with
 * `loadComponent`, so there is no WhatsNewModule any more.
 */
@Component({
  selector: 'app-whats-new',
  standalone: true,
  imports: [TypedFormsDemoComponent, StandaloneDemoComponent, PageTitleDemoComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>What's new in Angular {{ major }}</h1>
    <p>Angular 14 was released in June 2022. Try the demos, then read the list of other changes below.</p>
    <app-typed-forms-demo></app-typed-forms-demo>
    <app-standalone-demo></app-standalone-demo>
    <app-page-title-demo></app-page-title-demo>

    <h2>Also in Angular 14</h2>
    <ul>
      <li><strong>More extended diagnostics</strong>: since 13.2 the compiler warns about mistakes such as <code>([ngModel])</code> (an inverted "banana in a box"); 14.1 added more checks, such as a missing <code>let</code> in <code>*ngFor</code>.</li>
      <li><strong>Protected members</strong> of a component can be used in its template.</li>
      <li><code>ng completion</code> sets up shell autocompletion for the CLI.</li>
      <li>An experimental <strong>esbuild</strong>-based builder (<code>@angular-devkit/build-angular:browser-esbuild</code>).</li>
      <li>Angular 14.1 and 14.2 added <code>ComponentRef.setInput()</code>, the <code>CanMatch</code> guard, guards written as plain functions and the <code>NgOptimizedImage</code> directive (developer preview).</li>
    </ul>
  `,
})
export class WhatsNewComponent {
  readonly major = VERSION.major;
}
