/**
 * Functional HTTP interceptor that adds a tutorial version header to API
 * requests and records each one in the activity log.
 *
 * @author Animesh Kumar Dubey
 */
import { HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';

import { HttpActivityService } from './http-activity.service';

/** Header added to every demo API request. A real app might add an auth token here. */
export const TUTORIAL_HEADER = 'X-Tutorial-Version';

/**
 * A functional interceptor (Angular 15): a plain function instead of a class
 * implementing HttpInterceptor. It runs in an injection context, so it can
 * call inject() directly; registered with provideHttpClient(withInterceptors([...])).
 */
export const apiInterceptor: HttpInterceptorFn = (req, next) => {
  if (!req.url.startsWith('/api/')) {
    return next(req);
  }
  const tagged = req.clone({ setHeaders: { [TUTORIAL_HEADER]: 'angular-v15' } });
  inject(HttpActivityService).record({
    method: tagged.method,
    url: tagged.url,
    tutorialHeader: tagged.headers.get(TUTORIAL_HEADER),
  });
  return next(tagged);
};
