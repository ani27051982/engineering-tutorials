/**
 * Unit tests for todos.component.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';

import { TodosComponent } from '../../src/app/todos/todos.component';
import { button, byTestId, settle, submit, textsByTestId, typeInto } from '../helpers';

describe('TodosComponent', () => {
  async function render() {
    const fixture = TestBed.createComponent(TodosComponent);
    await settle(fixture);
    return fixture;
  }

  it('adds a todo on submit and clears the input', async () => {
    const fixture = await render();
    const root: HTMLElement = fixture.nativeElement;
    const input = byTestId<HTMLInputElement>(root, 'todo-input')!;
    expect(input.getAttribute('placeholder')).toBe('What needs doing?');
    typeInto(input, '  Walk the dog  ');
    await settle(fixture); // in the browser, the input event itself triggers change detection
    submit(root.querySelector('form')!);
    await settle(fixture);
    expect(textsByTestId(root, 'todo-title')).toEqual(['Walk the dog']);
    expect(byTestId(root, 'todo-remaining')?.textContent).toBe('1 item left');
    expect(input.value).toBe('');
  });

  it('shows the validation message in an alert and adds nothing', async () => {
    const fixture = await render();
    const root: HTMLElement = fixture.nativeElement;
    typeInto(byTestId<HTMLInputElement>(root, 'todo-input')!, '   ');
    button(root, 'Add').click();
    await settle(fixture);
    expect(root.querySelector('[role="alert"]')?.textContent).toBe('Title is required');
    expect(textsByTestId(root, 'todo-item')).toEqual([]);

    typeInto(byTestId<HTMLInputElement>(root, 'todo-input')!, 'Real task');
    button(root, 'Add').click();
    await settle(fixture);
    expect(root.querySelector('[role="alert"]')).toBeNull();
  });

  it('filters with the buttons and clears completed', async () => {
    const fixture = await render();
    const root: HTMLElement = fixture.nativeElement;
    for (const t of ['a', 'b', 'c']) {
      typeInto(byTestId<HTMLInputElement>(root, 'todo-input')!, t);
      button(root, 'Add').click();
      await settle(fixture);
    }
    (root.querySelector('input[aria-label="Toggle b"]') as HTMLInputElement).click();
    await settle(fixture);
    button(root, 'Active').click();
    await settle(fixture);
    expect(button(root, 'Active').getAttribute('aria-pressed')).toBe('true');
    expect(textsByTestId(root, 'todo-title')).toEqual(['a', 'c']);
    button(root, 'All').click();
    button(root, 'Clear completed').click();
    await settle(fixture);
    expect(textsByTestId(root, 'todo-title')).toEqual(['a', 'c']);
  });
});
