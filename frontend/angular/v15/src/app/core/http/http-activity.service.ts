/**
 * Service that records each API request seen by the functional interceptor so
 * the What's new page can display them.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable } from '@angular/core';
import { BehaviorSubject } from 'rxjs';

/** One request seen by the interceptor. */
export interface RequestRecord {
  method: string;
  url: string;
  /** The value of the header the interceptor added. */
  tutorialHeader: string | null;
}

/**
 * Remembers the requests apiInterceptor has seen, so the What's new page can
 * show that the functional interceptor really ran.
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
