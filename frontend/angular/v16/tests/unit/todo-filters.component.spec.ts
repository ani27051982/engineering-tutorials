/**
 * Unit tests for todo-filters.component.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';

import { TodoFiltersComponent } from '../../src/app/todos/todo-filters.component';
import { button } from '../helpers';

describe('TodoFiltersComponent', () => {
  it('marks the selected filter with aria-pressed and emits the chosen one', () => {
    const fixture = TestBed.createComponent(TodoFiltersComponent);
    fixture.componentRef.setInput('filter', 'active');
    fixture.detectChanges();
    const root: HTMLElement = fixture.nativeElement;
    expect(button(root, 'All').getAttribute('aria-pressed')).toBe('false');
    expect(button(root, 'Active').getAttribute('aria-pressed')).toBe('true');
    expect(button(root, 'Completed').getAttribute('aria-pressed')).toBe('false');

    const picked: string[] = [];
    fixture.componentInstance.filterChange.subscribe((f) => picked.push(f));
    button(root, 'Completed').click();
    expect(picked).toEqual(['completed']);
  });
});
