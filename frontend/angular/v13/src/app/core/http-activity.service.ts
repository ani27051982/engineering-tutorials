/**
 * Service that records each API request seen by the interceptor so the What's
 * new page can display them.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable } from '@angular/core';
import { BehaviorSubject } from 'rxjs';

/** One request seen by ApiInterceptor. */
export interface RequestRecord {
  method: string;
  url: string;
  /** The value of the header the interceptor added. */
  tutorialHeader: string | null;
  /** The REQUEST_LABEL the caller put in the request's HttpContext. */
  label: string;
}

/**
 * Remembers the requests ApiInterceptor has seen (tests and the What's new
 * page use it to show that the interceptor really ran).
 */
@Injectable({ providedIn: 'root' })
export class HttpActivityService {
  private readonly records = new BehaviorSubject<RequestRecord[]>([]);
  /** Every request so far, oldest first. */
  readonly records$ = this.records.asObservable();

  /** Adds one request to the log. */
  record(entry: RequestRecord): void {
    this.records.next([...this.records.value, entry]);
  }
}
