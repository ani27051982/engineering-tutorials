/**
 * Unit tests for shared.
 *
 * @author Animesh Kumar Dubey
 */
import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { activityInterceptor } from '../../src/app/core/http/activity.interceptor';
import { HttpActivity } from '../../src/app/core/http/http-activity';
import { MoneyPipe } from '../../src/app/shared/money.pipe';

describe('MoneyPipe', () => {
  it('formats cents with the shared formatCents', () => {
    expect(new MoneyPipe().transform(123456)).toBe('$1,234.56');
  });
});

describe('activityInterceptor', () => {
  it('counts requests while they are in flight, on success and on failure', () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(withInterceptors([activityInterceptor])), provideHttpClientTesting()],
    });
    const http = TestBed.inject(HttpClient);
    const controller = TestBed.inject(HttpTestingController);
    const activity = TestBed.inject(HttpActivity);

    http.get('/api/a').subscribe();
    http.get('/api/b').subscribe({ error: () => undefined });
    expect(activity.pending()).toBe(2);
    expect(activity.busy()).toBe(true);

    controller.expectOne('/api/a').flush({});
    controller.expectOne('/api/b').flush('x', { status: 404, statusText: 'Not Found' });
    expect(activity.pending()).toBe(0);
    expect(activity.busy()).toBe(false);
  });
});
