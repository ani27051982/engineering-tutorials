/**
 * Root service that tracks the number of in-flight HTTP requests in a signal,
 * with a computed busy flag.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable, computed, signal } from '@angular/core';

/**
 * Counts HTTP requests that have not finished yet. The state is a signal, so
 * any template that reads `pending()` updates by itself when it changes.
 */
@Injectable({ providedIn: 'root' })
export class HttpActivity {
  private readonly inFlight = signal(0);
  /** Requests started but not finished. */
  readonly pending = this.inFlight.asReadonly();
  /** True while at least one request is running. */
  readonly busy = computed(() => this.inFlight() > 0);

  /** Called by the interceptor when a request starts. */
  started(): void {
    this.inFlight.update((n) => n + 1);
  }

  /** Called by the interceptor when a request completes, fails or is cancelled. */
  finished(): void {
    this.inFlight.update((n) => Math.max(0, n - 1));
  }
}
