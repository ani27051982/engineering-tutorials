/**
 * Unit tests for shared.
 *
 * @author Animesh Kumar Dubey
 */
import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Subject } from 'rxjs';

import { activityInterceptor } from '../../src/app/core/http/activity.interceptor';
import { HttpActivity } from '../../src/app/core/http/http-activity';
import { LoadState, toLoadState } from '../../src/app/shared/load-state';
import { MoneyPipe } from '../../src/app/shared/money.pipe';

describe('MoneyPipe', () => {
  it('formats cents with the shared formatCents', () => {
    expect(new MoneyPipe().transform(123456)).toBe('$1,234.56');
  });
});

describe('toLoadState', () => {
  it('starts loading, then carries the data', () => {
    const source = new Subject<number>();
    const seen: LoadState<number>[] = [];
    toLoadState(source).subscribe((s) => seen.push(s));
    source.next(42);
    expect(seen).toEqual([
      { loading: true, error: false, data: null },
      { loading: false, error: false, data: 42 },
    ]);
  });

  it('turns an error into an error state instead of throwing', () => {
    const source = new Subject<number>();
    const seen: LoadState<number>[] = [];
    toLoadState(source).subscribe((s) => seen.push(s));
    source.error(new Error('down'));
    expect(seen[1]).toEqual({ loading: false, error: true, data: null });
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
