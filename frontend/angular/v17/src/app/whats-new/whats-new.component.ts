/**
 * What's new page for Angular 17 with live demos of built-in control flow,
 * deferrable views and signal inputs, model and output.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, VERSION } from '@angular/core';

import { ControlFlowDemoComponent } from './control-flow-demo.component';
import { DeferDemoComponent } from './defer-demo.component';
import { SignalInputsDemoComponent } from './signal-inputs-demo.component';

/**
 * What Angular 17 (November 2023) and its minor releases up to 17.3 added,
 * one section per feature, each with a live demo inside
 * `data-testid="whatsnew-demo"`.
 */
@Component({
  selector: 'app-whats-new',
  standalone: true,
  imports: [ControlFlowDemoComponent, DeferDemoComponent, SignalInputsDemoComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>What's new in Angular {{ major }}</h1>
    <p>
      Angular 17 was released in November 2023 with a new template syntax, deferrable views and a new build system.
      The minor releases 17.1 to 17.3 added signal-based inputs, model() and output().
    </p>

    <section>
      <h2>Built-in control flow (developer preview)</h2>
      <p>
        <code>&#64;if</code>, <code>&#64;for</code> and <code>&#64;switch</code> replace <code>*ngIf</code>,
        <code>*ngFor</code> and <code>ngSwitch</code>. <code>&#64;for</code> must say how to <code>track</code> items and
        has an <code>&#64;empty</code> block. Every template in this app uses them.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-control-flow-demo /></div>
    </section>

    <section>
      <h2>Deferrable views (developer preview)</h2>
      <p>
        <code>&#64;defer</code> splits part of a template, and the components it uses, into a lazily loaded chunk, with
        triggers such as <code>on idle</code>, <code>on viewport</code>, <code>on interaction</code> or
        <code>when condition</code>. The dashboard defers its category table <code>on idle</code>.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-defer-demo /></div>
    </section>

    <section>
      <h2>Signal inputs, model() and output() (developer preview)</h2>
      <p>
        <code>input()</code> (17.1) declares an input as a read-only signal, <code>model()</code> (17.2) a writable one
        that supports two-way binding, and <code>output()</code> (17.3) an output without <code>EventEmitter</code>. Since
        17.2 <code>[(x)]="someSignal"</code> also writes straight into a signal.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-signal-inputs-demo /></div>
    </section>

    <section>
      <h2>Also in 17</h2>
      <ul>
        <li>
          The <strong>application builder</strong> (esbuild, with a Vite-based dev server) is the default for new
          projects. This project uses it: <code>npm run build</code> writes <code>dist/angular-v17/browser</code>.
        </li>
        <li><code>signal()</code> and <code>computed()</code> are stable; <code>effect()</code> stays in developer preview.</li>
        <li>View transitions for router navigations with <code>withViewTransitions()</code> (developer preview).</li>
        <li><code>afterRender()</code> and <code>afterNextRender()</code> hooks (developer preview).</li>
        <li>Hydration for server-side rendering is stable, and <code>ng new</code> asks whether to enable SSR.</li>
        <li>New projects are standalone by default, and angular.dev launched (in preview) as the new documentation site.</li>
      </ul>
    </section>
  `,
})
export class WhatsNewComponent {
  readonly major = VERSION.major;
}
