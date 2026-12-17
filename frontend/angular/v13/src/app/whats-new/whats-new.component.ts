/**
 * What's new page for Angular 13 that hosts the dynamic component and RxJS
 * promise demos and lists other changes.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, VERSION } from '@angular/core';

/**
 * Angular 13 (November 2021) at a glance. Each `app-*-demo` is a small
 * working example; the list below them covers changes in the tooling and
 * packaging that cannot be shown on a page.
 */
@Component({
  selector: 'app-whats-new',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>What's new in Angular {{ major }}</h1>
    <p>Angular 13 was released in November 2021. Try the demos, then read the list of other changes below.</p>
    <app-dynamic-component-demo></app-dynamic-component-demo>
    <app-rxjs-promise-demo></app-rxjs-promise-demo>

    <h2>Also in Angular 13</h2>
    <ul>
      <li><strong>View Engine is removed</strong>: Ivy is the only compiler and renderer, so ngcc no longer has to convert Angular's own packages.</li>
      <li><strong>New Angular Package Format</strong>: libraries ship partially compiled Ivy code as ES2020 modules (<code>.mjs</code>), without UMD bundles.</li>
      <li><strong>Internet Explorer 11 is no longer supported</strong>, so the CLI drops differential loading and the IE polyfills.</li>
      <li><strong>Persistent build cache</strong> on disk (<code>.angular/cache</code>) is on by default and makes rebuilds faster.</li>
      <li><strong>TestBed tears down</strong> each test's module and components by default (<code>destroyAfterEach: true</code>).</li>
      <li>TypeScript 4.4 and RxJS 7.4 are the new minimums for new projects.</li>
    </ul>
  `,
})
export class WhatsNewComponent {
  readonly major = VERSION.major;
}
