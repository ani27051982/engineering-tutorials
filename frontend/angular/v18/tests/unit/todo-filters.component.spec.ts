/**
 * Unit tests for todo-filters.component.
 *
 * @author Animesh Kumar Dubey
 */
import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';

import { TodoFilter } from '../../src/app/core/logic/todos';
import { TodoFiltersComponent } from '../../src/app/todos/todo-filters.component';
import { button } from '../helpers';

/** A parent that binds the model() two-way to its own signal. */
@Component({
  standalone: true,
  imports: [TodoFiltersComponent],
  template: `<app-todo-filters [(filter)]="filter" />`,
})
class HostComponent {
  readonly filter = signal<TodoFilter>('active');
}

describe('TodoFiltersComponent (model())', () => {
  it('marks the selected filter with aria-pressed', () => {
    const fixture = TestBed.createComponent(HostComponent);
    fixture.detectChanges();
    const root: HTMLElement = fixture.nativeElement;
    expect(button(root, 'All').getAttribute('aria-pressed')).toBe('false');
    expect(button(root, 'Active').getAttribute('aria-pressed')).toBe('true');
    expect(button(root, 'Completed').getAttribute('aria-pressed')).toBe('false');
  });

  it("writes the picked filter back into the parent's signal", () => {
    const fixture = TestBed.createComponent(HostComponent);
    fixture.detectChanges();
    button(fixture.nativeElement, 'Completed').click();
    expect(fixture.componentInstance.filter()).toBe('completed');
    fixture.detectChanges();
    expect(button(fixture.nativeElement, 'Completed').getAttribute('aria-pressed')).toBe('true');
  });
});
