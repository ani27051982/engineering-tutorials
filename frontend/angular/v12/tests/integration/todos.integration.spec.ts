/**
 * The todos journey from the shared Playwright suite, run in jsdom against
 * the routed app: form, store, shared logic and template together.
 *
 * @author Animesh Kumar Dubey
 */
import { AppHarness, startApp } from '../support/app-harness';
import { alerts, allByTestId, button, byTestId, pressEnterIn, textOf, textsByTestId, typeInto } from '../support/dom';

async function add(app: AppHarness, title: string): Promise<void> {
  typeInto(byTestId(app.root, 'todo-input') as HTMLInputElement, title);
  await app.click(button(app.root, 'Add'));
}

describe('todos journey', () => {
  let app: AppHarness;

  beforeEach(async () => {
    app = await startApp('/todos');
  });

  it('adds todos with the button and with Enter', async () => {
    await add(app, 'Buy milk');
    const input = byTestId(app.root, 'todo-input') as HTMLInputElement;
    typeInto(input, '  Walk the dog  ');
    pressEnterIn(input);
    await app.settle();
    expect(textsByTestId(app.root, 'todo-title')).toEqual(['Buy milk', 'Walk the dog']);
    expect(textOf(byTestId(app.root, 'todo-remaining'))).toBe('2 items left');
    expect(input.value).toBe('');
  });

  it('rejects a blank title, then clears the alert on a valid add', async () => {
    await add(app, '   ');
    expect(alerts(app.root).map(textOf)).toEqual(['Title is required']);
    expect(allByTestId(app.root, 'todo-item')).toHaveLength(0);
    await add(app, 'Real task');
    expect(alerts(app.root)).toHaveLength(0);
  });

  it('toggles, filters and clears completed', async () => {
    for (const t of ['a', 'b', 'c']) await add(app, t);
    await app.click(app.root.querySelector<HTMLInputElement>('input[aria-label="Toggle b"]')!);
    expect(allByTestId(app.root, 'todo-item')[1].classList).toContain('done');
    expect(textOf(byTestId(app.root, 'todo-remaining'))).toBe('2 items left');

    await app.click(button(app.root, 'Active'));
    expect(button(app.root, 'Active').getAttribute('aria-pressed')).toBe('true');
    expect(button(app.root, 'All').getAttribute('aria-pressed')).toBe('false');
    expect(textsByTestId(app.root, 'todo-title')).toEqual(['a', 'c']);
    await app.click(button(app.root, 'Completed'));
    expect(textsByTestId(app.root, 'todo-title')).toEqual(['b']);
    await app.click(button(app.root, 'All'));

    await app.click(button(app.root, 'Clear completed'));
    expect(textsByTestId(app.root, 'todo-title')).toEqual(['a', 'c']);
  });

  it('deletes a todo', async () => {
    await add(app, 'keep');
    await add(app, 'drop');
    await app.click(button(app.root, 'Delete drop'));
    expect(textsByTestId(app.root, 'todo-title')).toEqual(['keep']);
    expect(textOf(byTestId(app.root, 'todo-remaining'))).toBe('1 item left');
  });

  it('keeps the list while visiting another lesson (the store is a singleton)', async () => {
    await add(app, 'remember me');
    await app.navigate('/');
    await app.navigate('/todos');
    expect(textsByTestId(app.root, 'todo-title')).toEqual(['remember me']);
  });
});
