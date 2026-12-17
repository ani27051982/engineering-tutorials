/**
 * Unit tests for todos.component.
 *
 * @author Animesh Kumar Dubey
 */
import { ComponentFixture, TestBed } from '@angular/core/testing';

import { SharedModule } from '../../src/app/shared/shared.module';
import { TodosComponent } from '../../src/app/todos/todos.component';
import { TodoStore } from '../../src/app/todos/todo-store.service';
import { alerts, allByTestId, button, byTestId, textOf, textsByTestId, typeInto } from '../support/dom';

describe('TodosComponent', () => {
  let fixture: ComponentFixture<TodosComponent>;

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [SharedModule], declarations: [TodosComponent] });
    fixture = TestBed.createComponent(TodosComponent);
    fixture.detectChanges();
  });

  function add(title: string): void {
    typeInto(byTestId(fixture, 'todo-input') as HTMLInputElement, title);
    button(fixture, 'Add').click();
    fixture.detectChanges();
  }

  it('renders the form the contract describes', () => {
    const input = byTestId(fixture, 'todo-input') as HTMLInputElement;
    expect(input.getAttribute('aria-label')).toBe('New todo');
    expect(input.placeholder).toBe('What needs doing?');
    expect(button(fixture, 'Add').type).toBe('submit');
    expect(textOf(byTestId(fixture, 'todo-remaining'))).toBe('0 items left');
  });

  it('adds a todo through the store and clears the input', () => {
    add('Buy milk');
    expect(textsByTestId(fixture, 'todo-title')).toEqual(['Buy milk']);
    expect((byTestId(fixture, 'todo-input') as HTMLInputElement).value).toBe('');
    const li = allByTestId(fixture, 'todo-item')[0];
    expect(li.querySelector('input[type=checkbox]')!.getAttribute('aria-label')).toBe('Toggle Buy milk');
  });

  it('shows the validation message as an alert', () => {
    add('x'.repeat(101));
    expect(alerts(fixture).map(textOf)).toEqual(['Title must be 100 characters or fewer']);
    expect(allByTestId(fixture, 'todo-item')).toHaveLength(0);
  });

  it('marks a done todo with the done class', () => {
    add('a');
    TestBed.inject(TodoStore).toggle(1);
    fixture.detectChanges();
    expect(allByTestId(fixture, 'todo-item')[0].classList).toContain('done');
    expect((allByTestId(fixture, 'todo-item')[0].querySelector('input') as HTMLInputElement).checked).toBe(true);
  });

  it('presses exactly one filter button', () => {
    button(fixture, 'Completed').click();
    fixture.detectChanges();
    const pressed = ['All', 'Active', 'Completed'].map((n) => button(fixture, n).getAttribute('aria-pressed'));
    expect(pressed).toEqual(['false', 'false', 'true']);
  });
});
