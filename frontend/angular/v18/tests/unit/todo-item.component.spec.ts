/**
 * Unit tests for todo-item.component.
 *
 * @author Animesh Kumar Dubey
 */
import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';

import { Todo } from '../../src/app/core/logic/todos';
import { TodoItemComponent } from '../../src/app/todos/todo-item.component';
import { button, byTestId } from '../helpers';

/** The item's selector is `li[app-todo-item]`, so test it inside a real list. */
@Component({
  standalone: true,
  imports: [TodoItemComponent],
  template: `<ul><li app-todo-item [todo]="todo" (toggle)="toggled.push($event)" (remove)="removed.push($event)"></li></ul>`,
})
class HostComponent {
  todo: Todo = { id: 7, title: 'Write tests', done: false };
  toggled: number[] = [];
  removed: number[] = [];
}

describe('TodoItemComponent', () => {
  function render(done: boolean) {
    const fixture = TestBed.createComponent(HostComponent);
    fixture.componentInstance.todo = { id: 7, title: 'Write tests', done };
    fixture.detectChanges();
    const li = fixture.nativeElement.querySelector('li') as HTMLLIElement;
    return { fixture, li };
  }

  it('renders the title, an accessible checkbox and a delete button on the <li>', () => {
    const { li } = render(false);
    expect(li.getAttribute('data-testid')).toBe('todo-item');
    expect(li.classList.contains('done')).toBe(false);
    expect(byTestId(li, 'todo-title')?.textContent).toBe('Write tests');
    expect(li.querySelector('input')?.getAttribute('aria-label')).toBe('Toggle Write tests');
    expect(button(li, 'Delete Write tests')).toBeTruthy();
  });

  it('marks a done todo with the class "done" and a checked box', () => {
    const { li } = render(true);
    expect(li.classList.contains('done')).toBe(true);
    expect((li.querySelector('input') as HTMLInputElement).checked).toBe(true);
  });

  it('emits the id from toggle and remove', () => {
    const { fixture, li } = render(false);
    (li.querySelector('input') as HTMLInputElement).click();
    button(li, 'Delete Write tests').click();
    expect(fixture.componentInstance.toggled).toEqual([7]);
    expect(fixture.componentInstance.removed).toEqual([7]);
  });
});
