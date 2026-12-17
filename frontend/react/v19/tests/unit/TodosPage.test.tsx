/**
 * Unit tests for TodosPage.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createTodoApi, type TodoApi } from '../../src/todos/todoApi';
import { TodosPage } from '../../src/todos/TodosPage';

const titles = () => screen.queryAllByTestId('todo-title').map((el) => el.textContent);

/** Types into the todo input (a controlled input, cleared on every add). */
async function typeTodo(user: ReturnType<typeof userEvent.setup>, text: string) {
  await user.type(screen.getByTestId('todo-input'), text);
}

async function setup(titlesToAdd: string[] = [], todoApi: TodoApi = createTodoApi(0)) {
  const user = userEvent.setup();
  render(<TodosPage todoApi={todoApi} />);
  for (const title of titlesToAdd) {
    await typeTodo(user, title);
    await user.click(screen.getByRole('button', { name: 'Add' }));
    // Wait until the save finished (the checkbox is enabled again).
    await waitFor(() => expect(screen.getByRole('checkbox', { name: `Toggle ${title}` })).toBeEnabled());
  }
  return user;
}

describe('TodosPage (Actions + useOptimistic)', () => {
  it('adds a trimmed todo with Enter and clears the input', async () => {
    const user = await setup();
    await typeTodo(user, '  Walk the dog  {Enter}');
    await waitFor(() => expect(titles()).toEqual(['Walk the dog']));
    expect(screen.getByTestId('todo-input')).toHaveValue('');
    await waitFor(() => expect(screen.getByTestId('todo-remaining')).toHaveTextContent('1 item left'));
    expect(document.title).toBe('Todos · React 19 tutorial');
  });

  it('shows the todo optimistically while the save is pending', async () => {
    let finish!: () => void;
    const api: TodoApi = { save: () => new Promise<void>((r) => (finish = r)) };
    const user = await setup([], api);
    await typeTodo(user, 'Buy milk{Enter}');
    const item = await screen.findByTestId('todo-item');
    expect(item).toHaveClass('pending');
    expect(within(item).getByRole('checkbox')).toBeDisabled();
    expect(screen.getByTestId('todo-remaining')).toHaveTextContent('0 items left');
    finish();
    await waitFor(() => expect(screen.getByTestId('todo-item')).not.toHaveClass('pending'));
    expect(titles()).toEqual(['Buy milk']);
    expect(screen.getByTestId('todo-remaining')).toHaveTextContent('1 item left');
  });

  it('clears the input at once, so the next todo can be typed while one saves', async () => {
    const user = await setup([], createTodoApi(30));
    await typeTodo(user, 'first{Enter}');
    // The input was cleared as soon as "first" was submitted, while it saves.
    expect(screen.getByTestId('todo-input')).toHaveValue('');
    await typeTodo(user, 'second{Enter}');
    await waitFor(() => expect(titles()).toEqual(['first', 'second']));
    await waitFor(() => expect(screen.getByTestId('todo-remaining')).toHaveTextContent('2 items left'));
  });

  it('shows the validation message for a blank title and adds nothing', async () => {
    const user = await setup();
    await typeTodo(user, '   ');
    await user.click(screen.getByRole('button', { name: 'Add' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Title is required');
    expect(screen.queryAllByTestId('todo-item')).toHaveLength(0);
    await typeTodo(user, 'Real task{Enter}');
    await waitFor(() => expect(screen.queryByRole('alert')).not.toBeInTheDocument());
  });

  it('toggles, filters with aria-pressed and clears completed', async () => {
    const user = await setup(['a', 'b', 'c']);
    await user.click(screen.getByRole('checkbox', { name: 'Toggle b' }));
    expect(screen.getAllByTestId('todo-item')[1]).toHaveClass('done');
    await user.click(screen.getByRole('button', { name: 'Active' }));
    expect(screen.getByRole('button', { name: 'Active' })).toHaveAttribute('aria-pressed', 'true');
    expect(titles()).toEqual(['a', 'c']);
    await user.click(screen.getByRole('button', { name: 'Completed' }));
    expect(titles()).toEqual(['b']);
    await user.click(screen.getByRole('button', { name: 'All' }));
    await user.click(screen.getByRole('button', { name: 'Clear completed' }));
    expect(titles()).toEqual(['a', 'c']);
  });

  it('deletes a todo', async () => {
    const user = await setup(['keep', 'drop']);
    await user.click(screen.getByRole('button', { name: 'Delete drop' }));
    expect(titles()).toEqual(['keep']);
    expect(screen.getByTestId('todo-remaining')).toHaveTextContent('1 item left');
  });
});
