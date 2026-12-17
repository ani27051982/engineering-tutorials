/**
 * Demo component that sends a request labelled through HttpContext and lists
 * what the API interceptor recorded.
 *
 * @author Animesh Kumar Dubey
 */
import { HttpClient, HttpContext } from '@angular/common/http';
import { ChangeDetectionStrategy, Component } from '@angular/core';

import { REQUEST_LABEL } from '../../core/api.interceptor';
import { HttpActivityService } from '../../core/http-activity.service';
import { PRODUCTS_URL } from '../../catalog/product.service';

/**
 * HttpContext (Angular 12) passes metadata from the caller to interceptors.
 * The button sends a request with REQUEST_LABEL set; ApiInterceptor reads it
 * and the log below shows what it saw. The catalogue's own requests use the
 * token's default, 'app'.
 */
@Component({
  selector: 'app-http-context-demo',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="demo" data-testid="whatsnew-demo">
      <h2><code>HttpContext</code> for interceptors</h2>
      <p>Send a request labelled through its HttpContext; the interceptor logs the label it received.</p>
      <button type="button" (click)="send()">Send a labelled request</button>
      <ul data-testid="http-log">
        <li *ngFor="let entry of records$ | async">
          {{ entry.method }} {{ entry.url }}: label "{{ entry.label }}", header {{ entry.tutorialHeader }}
        </li>
      </ul>
    </section>
  `,
})
export class HttpContextDemoComponent {
  readonly records$ = this.activity.records$;

  constructor(private readonly http: HttpClient, private readonly activity: HttpActivityService) {}

  /** Fires one GET with the context token set. The body is not needed. */
  send(): void {
    const context = new HttpContext().set(REQUEST_LABEL, "what's new demo");
    this.http.get(PRODUCTS_URL, { context }).subscribe({ error: () => undefined });
  }
}
