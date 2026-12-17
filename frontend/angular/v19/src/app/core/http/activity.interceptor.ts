import { HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { finalize } from 'rxjs';

import { HttpActivity } from './http-activity';

/**
 * A functional interceptor: a plain function instead of a class. It runs in
 * an injection context, so inject() works directly. finalize() fires on
 * success, error and unsubscribe alike, so the counter can never get stuck.
 */
export const activityInterceptor: HttpInterceptorFn = (req, next) => {
  const activity = inject(HttpActivity);
  activity.started();
  return next(req).pipe(finalize(() => activity.finished()));
};
