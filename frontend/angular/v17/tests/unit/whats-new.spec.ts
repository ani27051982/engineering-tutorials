/**
 * Unit tests for whats-new.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';

import { ControlFlowDemoComponent } from '../../src/app/whats-new/control-flow-demo.component';
import { DeferDemoComponent } from '../../src/app/whats-new/defer-demo.component';
import { firstPrimes } from '../../src/app/whats-new/prime-table.component';
import { SignalInputsDemoComponent } from '../../src/app/whats-new/signal-inputs-demo.component';
import { WhatsNewComponent } from '../../src/app/whats-new/whats-new.component';
import { allByTestId, button, byTestId, heading, settle, text } from '../helpers';

describe("What's new in 17", () => {
  it('renders the heading and one demo per feature', () => {
    const fixture = TestBed.createComponent(WhatsNewComponent);
    fixture.detectChanges();
    expect(heading(fixture.nativeElement)).toBe("What's new in Angular 17");
    expect(allByTestId(fixture.nativeElement, 'whatsnew-demo')).toHaveLength(3);
  });

  it('control flow demo: @empty, @for with $last, @switch and @if/@else', async () => {
    const fixture = TestBed.createComponent(ControlFlowDemoComponent);
    await settle(fixture);
    const root: HTMLElement = fixture.nativeElement;
    expect(text(byTestId(root, 'cf-list'))).toBe('No fruit yet.');
    button(root, 'Add a fruit').click();
    button(root, 'Add a fruit').click();
    await settle(fixture);
    expect(Array.from(root.querySelectorAll('[data-testid="cf-list"] li')).map((li) => text(li))).toEqual([
      '1. apple',
      '2. banana (newest)',
    ]);
    button(root, 'count').click();
    await settle(fixture);
    expect(text(byTestId(root, 'cf-count'))).toBe('Only 2');
    button(root, 'Add a fruit').click();
    await settle(fixture);
    expect(text(byTestId(root, 'cf-count'))).toBe('Plenty of fruit: 3');
    button(root, 'json').click();
    await settle(fixture);
    expect(text(byTestId(root, 'cf-json'))).toBe('["apple","banana","cherry"]');
  });

  it('defer demo: shows the placeholder, then the deferred component after a click', async () => {
    const fixture = TestBed.createComponent(DeferDemoComponent);
    await settle(fixture);
    const root: HTMLElement = fixture.nativeElement;
    expect(byTestId(root, 'primes')).toBeNull();
    button(root, 'Load the prime table').click();
    await settle(fixture);
    expect(text(byTestId(root, 'primes'))).toBe('First 12 primes: 2, 3, 5, 7, 11, 13, 17, 19, 23, 29, 31, 37');
  });

  it('firstPrimes is plain trial division', () => {
    expect(firstPrimes(5)).toEqual([2, 3, 5, 7, 11]);
  });

  it('signal inputs demo: model() writes back to the parent and output() fires', async () => {
    const fixture = TestBed.createComponent(SignalInputsDemoComponent);
    await settle(fixture);
    const root: HTMLElement = fixture.nativeElement;
    expect(byTestId(root, 'rating-value')?.textContent).toBe('3');
    expect(root.querySelectorAll('button[aria-pressed="true"]')).toHaveLength(3);
    button(root, '5★').click();
    await settle(fixture);
    expect(byTestId(root, 'rating-value')?.textContent).toBe('5');
    expect(byTestId(root, 'rating-commits')?.textContent).toBe('1');
    button(root, 'Reset from the parent').click();
    await settle(fixture);
    expect(root.querySelectorAll('button[aria-pressed="true"]')).toHaveLength(0);
  });
});
