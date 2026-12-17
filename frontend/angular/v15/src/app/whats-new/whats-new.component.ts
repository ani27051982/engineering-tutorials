/**
 * Default-exported standalone What's new page for Angular 15 hosting the host
 * directives, optimized image and functional API demos.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, VERSION } from '@angular/core';

import { FunctionalApisDemoComponent } from './demos/functional-apis-demo.component';
import { HostDirectivesDemoComponent } from './demos/host-directives-demo.component';
import { OptimizedImageDemoComponent } from './demos/optimized-image-demo.component';

/**
 * Angular 15 (November 2022) at a glance. Exported as the module's default
 * export as well: since Angular 15 the router unwraps it, so app.routes.ts
 * can write `loadComponent: () => import('./whats-new/whats-new.component')`.
 */
@Component({
  selector: 'app-whats-new',
  standalone: true,
  imports: [HostDirectivesDemoComponent, OptimizedImageDemoComponent, FunctionalApisDemoComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>What's new in Angular {{ major }}</h1>
    <p>Angular 15 was released in November 2022. Try the demos, then read the list of other changes below.</p>
    <app-host-directives-demo></app-host-directives-demo>
    <app-optimized-image-demo></app-optimized-image-demo>
    <app-functional-apis-demo></app-functional-apis-demo>

    <h2>Also in Angular 15</h2>
    <ul>
      <li><strong>Standalone APIs are stable</strong>: this whole app is standalone, booted with <code>bootstrapApplication()</code> and configured with <code>provideRouter()</code> and <code>provideHttpClient()</code>.</li>
      <li>The router <strong>unwraps default exports</strong> in <code>loadComponent</code> and <code>loadChildren</code> (this page is loaded that way).</li>
      <li><strong>Better stack traces</strong>: errors show your code and skip framework and zone.js frames.</li>
      <li><code>routerLinkActive</code> gained <code>ariaCurrentWhenActive</code> (used in the nav above).</li>
      <li>Angular 15.2 added <code>RouterTestingHarness</code> (used in this project's tests) and deprecated class-based guards in favour of functions.</li>
    </ul>
  `,
})
export class WhatsNewComponent {
  readonly major = VERSION.major;
}

export default WhatsNewComponent;
