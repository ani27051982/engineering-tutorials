/**
 * Unit tests for cart-summary.component.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';

import { CartSummaryComponent } from '../../src/app/catalog/cart-summary.component';
import { button, byTestId } from '../helpers';

describe('CartSummaryComponent', () => {
  it('shows the count and formatted total and emits clear', () => {
    const fixture = TestBed.createComponent(CartSummaryComponent);
    fixture.componentRef.setInput('count', 3);
    fixture.componentRef.setInput('totalCents', 9597);
    fixture.detectChanges();
    const root: HTMLElement = fixture.nativeElement;
    expect(byTestId(root, 'cart-count')?.textContent).toBe('3');
    expect(byTestId(root, 'cart-total')?.textContent).toBe('$95.97');

    let cleared = 0;
    fixture.componentInstance.clear.subscribe(() => cleared++);
    button(root, 'Clear cart').click();
    expect(cleared).toBe(1);
  });
});
