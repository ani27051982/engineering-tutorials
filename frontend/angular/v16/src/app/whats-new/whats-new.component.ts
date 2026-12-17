/**
 * What's new page for Angular 16 with live demos of signals, RxJS interop,
 * input options, DestroyRef and router input binding.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, VERSION } from '@angular/core';
import { RouterLink } from '@angular/router';

import { DestroyRefDemoComponent } from './destroy-ref-demo.component';
import { InputsDemoComponent } from './inputs-demo.component';
import { InteropDemoComponent } from './interop-demo.component';
import { SignalsDemoComponent } from './signals-demo.component';

/**
 * What Angular 16 (May 2023) added, one section per feature, each with a
 * live demo inside `data-testid="whatsnew-demo"`.
 */
@Component({
  selector: 'app-whats-new',
  standalone: true,
  imports: [RouterLink, SignalsDemoComponent, InteropDemoComponent, InputsDemoComponent, DestroyRefDemoComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>What's new in Angular {{ major }}</h1>
    <p>Angular 16 was released in May 2023. Its headline is signals; most of the rest makes components safer to write.</p>

    <section>
      <h2>Signals (developer preview)</h2>
      <p>
        <code>signal()</code> holds a value and tells Angular who read it, <code>computed()</code> derives a cached value,
        and <code>effect()</code> runs side effects when what it read changes. The todo and cart stores in this app are
        built on them.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-signals-demo /></div>
    </section>

    <section>
      <h2>RxJS interop (developer preview)</h2>
      <p>
        <code>toSignal()</code> subscribes to an Observable and exposes its latest value as a signal;
        <code>toObservable()</code> goes the other way. The catalogue turns its HTTP request and its form into signals with
        <code>toSignal()</code>.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-interop-demo /></div>
    </section>

    <section>
      <h2>Required inputs and input transforms</h2>
      <p>
        <code>&#64;Input(&#123; required: true &#125;)</code> makes a missing binding a compile error (16.0).
        <code>transform</code> converts the bound value, with <code>booleanAttribute</code> and <code>numberAttribute</code>
        built in (16.1).
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-inputs-demo /></div>
    </section>

    <section>
      <h2>DestroyRef and takeUntilDestroyed()</h2>
      <p>
        <code>DestroyRef</code> can be injected anywhere to run code on destroy, and <code>takeUntilDestroyed()</code> ends
        a subscription with its component: no more <code>ngOnDestroy</code> plus a <code>Subject</code>.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-destroy-ref-demo /></div>
    </section>

    <section>
      <h2>Router input binding</h2>
      <p>
        With <code>provideRouter(routes, withComponentInputBinding())</code>, route params, query params and route data
        are set on the routed component's inputs. The catalogue reads <code>?category=</code> and <code>?q=</code> this way.
      </p>
      <div class="demo" data-testid="whatsnew-demo">
        <ul>
          <li><a routerLink="/catalog" [queryParams]="{ category: 'toys' }">Catalog filtered to toys</a></li>
          <li><a routerLink="/catalog" [queryParams]="{ category: 'books', q: 'code' }">Books matching "code"</a></li>
        </ul>
      </div>
    </section>

    <section>
      <h2>Also in 16</h2>
      <ul>
        <li>
          An esbuild-based build (<code>browser-esbuild</code>, developer preview). This project keeps the webpack
          <code>browser</code> builder for <code>npm run build</code>; try <code>npm run build:esbuild</code> to compare.
        </li>
        <li>Self-closing component tags such as <code>&lt;router-outlet /&gt;</code> (added in 15.1, highlighted in the 16 release).</li>
        <li><code>ng new --standalone</code> generates a standalone app with <code>app.config.ts</code>, the layout this project uses.</li>
        <li>Non-destructive hydration for server-side rendering (developer preview; this app has no SSR).</li>
        <li>Experimental Jest support in the CLI. This project uses jest-preset-angular instead, the same way in every version.</li>
      </ul>
    </section>
  `,
})
export class WhatsNewComponent {
  readonly major = VERSION.major;
}
