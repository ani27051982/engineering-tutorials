/**
 * Demo of resource() loading a person by id from a fake API with aborts,
 * showing its status, value and errors.
 *
 * @author Animesh Kumar Dubey
 */
import { ChangeDetectionStrategy, Component, ResourceStatus, computed, input, resource, signal } from '@angular/core';

/** The "server" this demo talks to. */
export const PEOPLE = ['Ada Lovelace', 'Grace Hopper', 'Alan Turing', 'Margaret Hamilton'];

/** A fake API call: resolves after `delayMs`, rejects for unknown ids, and honours an AbortSignal. */
export function fetchPerson(id: number, delayMs: number, abortSignal: AbortSignal): Promise<string> {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => (PEOPLE[id] ? resolve(PEOPLE[id]) : reject(new Error(`No person ${id}`))), delayMs);
    abortSignal.addEventListener('abort', () => {
      clearTimeout(timer);
      reject(new Error('aborted'));
    });
  });
}

/**
 * `resource()` (experimental in 19): async data as signals. Whenever
 * `request` changes, Angular aborts the previous load (through
 * `abortSignal`) and calls `loader` again; `status()`, `isLoading()`,
 * `value()` and `error()` follow along. The catalogue and the dashboard use
 * its RxJS twin, `rxResource()`, with HttpClient.
 */
@Component({
  selector: 'app-resource-demo',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="toolbar">
      <button type="button" (click)="id.set(id() - 1)" [disabled]="id() === 0">Previous</button>
      <span>id {{ id() }}</span>
      <button type="button" (click)="id.set(id() + 1)">Next</button>
      <button type="button" (click)="person.reload()">Reload</button>
    </div>
    <p>
      status: <code data-testid="resource-status">{{ statusName() }}</code> ·
      @if (person.isLoading()) {
        <span data-testid="resource-value">loading…</span>
      } @else if (person.error()) {
        <span data-testid="resource-value" role="status">not found</span>
      } @else {
        <strong data-testid="resource-value">{{ person.value() }}</strong>
      }
    </p>
  `,
})
export class ResourceDemoComponent {
  /** Simulated network delay (an input so tests can shorten it). */
  readonly delayMs = input(400);
  readonly id = signal(0);
  readonly person = resource({
    request: () => this.id(),
    loader: ({ request, abortSignal }) => fetchPerson(request, this.delayMs(), abortSignal),
  });
  /** status() is a numeric ResourceStatus enum in 19 (string names arrive in 20), so look the name up. */
  readonly statusName = computed(() => ResourceStatus[this.person.status()]);
}
