/**
 * Class-based HTTP interceptor that adds a tutorial header to API requests and
 * logs each request's HttpContext label.
 *
 * @author Animesh Kumar Dubey
 */
import {
  HttpContextToken,
  HttpEvent,
  HttpHandler,
  HttpInterceptor,
  HttpRequest,
} from '@angular/common/http';
import { Injectable } from '@angular/core';
import { Observable } from 'rxjs';

import { HttpActivityService } from './http-activity.service';

/** Header added to every demo API request. A real app might add an auth token here. */
export const TUTORIAL_HEADER = 'X-Tutorial-Version';

/**
 * HttpContext (new in Angular 12) carries per-request metadata to
 * interceptors without abusing headers or URL parameters. The factory gives
 * the value used when a request does not set the token.
 */
export const REQUEST_LABEL = new HttpContextToken<string>(() => 'app');

/**
 * A class-based interceptor, the only kind Angular 12 has. Registered in
 * AppModule with the HTTP_INTERCEPTORS multi-provider; Angular 15 replaces
 * this with a plain function passed to withInterceptors().
 */
@Injectable()
export class ApiInterceptor implements HttpInterceptor {
  constructor(private readonly activity: HttpActivityService) {}

  intercept(req: HttpRequest<unknown>, next: HttpHandler): Observable<HttpEvent<unknown>> {
    if (!req.url.startsWith('/api/')) {
      return next.handle(req);
    }
    // Requests are immutable: clone() returns a copy with the extra header.
    const tagged = req.clone({ setHeaders: { [TUTORIAL_HEADER]: 'angular-v12' } });
    this.activity.record({
      method: tagged.method,
      url: tagged.url,
      tutorialHeader: tagged.headers.get(TUTORIAL_HEADER),
      label: tagged.context.get(REQUEST_LABEL),
    });
    return next.handle(tagged);
  }
}
