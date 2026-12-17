/**
 * What's new page for Angular 19 with demos of linkedSignal, resource,
 * afterRenderEffect and standalone by default, plus hydration notes.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, VERSION } from '@angular/core';

import { AfterRenderEffectDemoComponent } from './after-render-effect-demo.component';
import { LinkedSignalDemoComponent } from './linked-signal-demo.component';
import { ResourceDemoComponent } from './resource-demo.component';
import { StandaloneDemoComponent } from './standalone-demo.component';

/**
 * What Angular 19 (November 2024) and its minor releases up to 19.2 added,
 * one section per feature, each with a live demo inside
 * `data-testid="whatsnew-demo"`.
 */
@Component({
  selector: 'app-whats-new',
  imports: [LinkedSignalDemoComponent, ResourceDemoComponent, AfterRenderEffectDemoComponent, StandaloneDemoComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>What's new in Angular {{ major }}</h1>
    <p>
      Angular 19 was released in November 2024. It made standalone the default, stabilised the signal-based component
      APIs and <code>&#64;let</code>, and added new reactive primitives for derived and asynchronous state.
    </p>

    <section>
      <h2>linkedSignal()</h2>
      <p>
        A writable signal that is reset by a computation when its source changes: state that depends on other state but
        can still be edited. Experimental in 19.0, developer preview in later 19.x releases. The catalogue's category
        select is a <code>linkedSignal</code> of the <code>?category=</code> input.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-linked-signal-demo /></div>
    </section>

    <section>
      <h2>resource() and rxResource() (experimental)</h2>
      <p>
        Async data as signals: a <code>request</code> function, a <code>loader</code> that returns a Promise
        (<code>resource</code>) or an Observable (<code>rxResource</code>), and <code>value()</code>,
        <code>status()</code>, <code>isLoading()</code>, <code>error()</code> and <code>reload()</code>. The catalogue and
        the dashboard load their data with <code>rxResource</code>. 19.2 added <code>httpResource()</code>.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-resource-demo /></div>
    </section>

    <section>
      <h2>afterRenderEffect() (experimental)</h2>
      <p>
        An effect that runs after rendering, for DOM work. Signal queries such as <code>viewChild()</code> are stable in
        19, as are <code>input()</code>, <code>model()</code> and <code>output()</code>.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-after-render-effect-demo /></div>
    </section>

    <section>
      <h2>Standalone by default</h2>
      <p>
        Components, directives and pipes are standalone unless they say <code>standalone: false</code>;
        <code>ng update</code> removes the now-redundant <code>standalone: true</code> flags, as this project's code shows.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-standalone-demo /></div>
    </section>

    <section>
      <h2>Incremental hydration (developer preview, explained only)</h2>
      <p>
        For server-side rendered apps, <code>&#64;defer</code> blocks can stay as dehydrated server HTML until a trigger
        fires, and only then download and hydrate their code. This app has no SSR, so there is nothing to demo; the
        syntax is <code>&#64;defer (hydrate on viewport) &#123; ... &#125;</code>, enabled with
        <code>provideClientHydration(withIncrementalHydration())</code>.
      </p>
    </section>

    <section>
      <h2>Also in 19</h2>
      <ul>
        <li><code>&#64;let</code> is stable.</li>
        <li><code>effect()</code> stays in developer preview but its timing changed, and <code>allowSignalWrites</code> is no longer needed.</li>
        <li>Zoneless change detection is still experimental; this app keeps it on, as in 18.</li>
        <li>Hot module replacement for styles (templates behind a flag), and route-level render modes for SSR.</li>
      </ul>
    </section>
  `,
})
export class WhatsNewComponent {
  readonly major = VERSION.major;
}
