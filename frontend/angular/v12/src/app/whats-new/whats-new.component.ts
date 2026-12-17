/**
 * What's new page for Angular 12 that hosts the nullish, min/max and
 * HttpContext demos and lists tooling changes.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, VERSION } from '@angular/core';

/**
 * Angular 12 (May 2021) at a glance. Each `app-*-demo` is a small working
 * example; the list below them covers changes that live in the tooling and
 * cannot be shown on a page.
 */
@Component({
  selector: 'app-whats-new',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>What's new in Angular {{ major }}</h1>
    <p>Angular 12 was released in May 2021. Try the demos, then read the list of tooling changes below.</p>
    <app-nullish-demo></app-nullish-demo>
    <app-min-max-demo></app-min-max-demo>
    <app-http-context-demo></app-http-context-demo>

    <h2>Also in Angular 12</h2>
    <ul>
      <li><strong>Ivy everywhere</strong>: the old View Engine compiler and renderer are deprecated; libraries can ship partially compiled Ivy code.</li>
      <li><strong>Strict mode by default</strong>: <code>ng new</code> turns on TypeScript strict mode and strict template type checking (this project uses both).</li>
      <li><strong>Production builds by default</strong>: <code>ng build</code> now means <code>ng build --configuration production</code>.</li>
      <li><strong>Webpack 5</strong> powers the CLI build, and <strong>critical CSS is inlined</strong> into index.html in production builds.</li>
      <li>Internet Explorer 11 support is <strong>deprecated</strong> (removed in Angular 13).</li>
    </ul>
  `,
})
export class WhatsNewComponent {
  readonly major = VERSION.major;
}
