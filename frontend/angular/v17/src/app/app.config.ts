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
 * Everything the app provides, in one place. main.ts and the integration
 * tests use the same config, so the tests boot the real app.
 */
export const appConfig: ApplicationConfig = {
  providers: [
    // Route params and query params arrive as component inputs; since 17.1
    // that includes signal inputs declared with input().
    provideRouter(routes, withComponentInputBinding()),
    // A functional interceptor: a plain function registered with withInterceptors().
    provideHttpClient(withInterceptors([activityInterceptor])),
  ],
};
