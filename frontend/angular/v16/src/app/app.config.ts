/**
 * Application config that provides the router with component input binding and
 * HttpClient with the activity interceptor.
 *
 * @author Animesh Kumar Dubey
 */
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { ApplicationConfig } from '@angular/core';
import { provideRouter, withComponentInputBinding } from '@angular/router';

import { routes } from './app.routes';
import { activityInterceptor } from './core/http/activity.interceptor';

/**
 * Everything the app provides, in one place (the CLI generates this file
 * since Angular 16 when you run `ng new --standalone`). main.ts and the
 * integration tests use the same config, so the tests boot the real app.
 */
export const appConfig: ApplicationConfig = {
  providers: [
    // withComponentInputBinding() (new in 16) hands route params, query params
    // and route data to the routed component's @Input()s. The catalogue reads
    // ?category=toys this way instead of injecting ActivatedRoute.
    provideRouter(routes, withComponentInputBinding()),
    // A functional interceptor: a plain function registered with withInterceptors().
    provideHttpClient(withInterceptors([activityInterceptor])),
  ],
};
