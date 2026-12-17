/**
 * What's new page for Angular 18 with demos of zoneless change detection, @let,
 * function redirects, ng-content defaults and form events.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, VERSION, signal } from '@angular/core';
import { RouterLink } from '@angular/router';

import { NoticeComponent } from '../shared/notice.component';
import { FormEventsDemoComponent } from './form-events-demo.component';
import { LetDemoComponent } from './let-demo.component';
import { ZonelessDemoComponent } from './zoneless-demo.component';

/**
 * What Angular 18 (May 2024) and 18.1 added, one section per feature, each
 * with a live demo inside `data-testid="whatsnew-demo"`.
 */
@Component({
  selector: 'app-whats-new',
  standalone: true,
  imports: [RouterLink, NoticeComponent, ZonelessDemoComponent, LetDemoComponent, FormEventsDemoComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h1>What's new in Angular {{ major }}</h1>
    <p>
      Angular 18 was released in May 2024. It introduced experimental zoneless change detection, made the v17 control
      flow and deferrable views stable, and 18.1 added <code>&#64;let</code>.
    </p>

    <section>
      <h2>Zoneless change detection (experimental)</h2>
      <p>
        <code>provideExperimentalZonelessChangeDetection()</code> drops zone.js. Angular renders when a signal read by a
        template changes, after template events, on <code>markForCheck()</code> and with the <code>async</code> pipe. This
        whole app runs that way.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-zoneless-demo /></div>
    </section>

    <section>
      <h2>&#64;let template variables (18.1, developer preview)</h2>
      <p>
        <code>&#64;let name = expression;</code> declares a read-only variable in a template. The catalogue and the
        dashboard use it to name the loaded data.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-let-demo /></div>
    </section>

    <section>
      <h2>Redirects as functions</h2>
      <p>
        A route's <code>redirectTo</code> can be a function of the matched route that returns a URL string or a
        <code>UrlTree</code>. In <code>app.routes.ts</code>, <code>/shop/:category</code> redirects to
        <code>/catalog?category=…</code>.
      </p>
      <div class="demo" data-testid="whatsnew-demo">
        <ul>
          <li><a routerLink="/shop/toys">/shop/toys</a></li>
          <li><a routerLink="/shop/kitchen">/shop/kitchen</a></li>
        </ul>
      </div>
    </section>

    <section>
      <h2>Default content in ng-content</h2>
      <p>
        Content written inside <code>&lt;ng-content&gt;</code> is shown when the parent projects nothing. The empty todo
        list uses <code>&lt;app-notice /&gt;</code> this way.
      </p>
      <div class="demo" data-testid="whatsnew-demo">
        <label><input type="checkbox" data-testid="notice-toggle" [checked]="custom()" (change)="custom.set(!custom())" /> project my own text</label>
        <p data-testid="notice-output">
          @if (custom()) {
            <app-notice>You projected this text.</app-notice>
          } @else {
            <app-notice />
          }
        </p>
      </div>
    </section>

    <section>
      <h2>Unified form control events</h2>
      <p>
        <code>control.events</code> emits <code>ValueChangeEvent</code>, <code>StatusChangeEvent</code>,
        <code>TouchedChangeEvent</code>, <code>PristineChangeEvent</code> and, on forms, submit and reset events. The
        sign-in form listens to it to hide its error when you type.
      </p>
      <div class="demo" data-testid="whatsnew-demo"><app-form-events-demo /></div>
    </section>

    <section>
      <h2>Also in 18</h2>
      <ul>
        <li>Built-in control flow (<code>&#64;if</code>, <code>&#64;for</code>, <code>&#64;switch</code>) and <code>&#64;defer</code> are stable.</li>
        <li>New projects get <code>provideZoneChangeDetection(&#123; eventCoalescing: true &#125;)</code> and a <code>public/</code> folder for static files.</li>
        <li>Event replay for server-side rendering (developer preview), i18n hydration, and angular.dev as the official docs.</li>
        <li><code>input()</code>, <code>model()</code>, <code>output()</code> and signal queries remain in developer preview.</li>
      </ul>
    </section>
  `,
})
export class WhatsNewComponent {
  readonly major = VERSION.major;
  /** Whether the ng-content demo projects its own text. */
  readonly custom = signal(false);
}
