/**
 * The todos journey from the shared e2e suite, in jsdom.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import TodosPage from '@/app/todos/page';

async function add(title: string) {
  const input = screen.getByTestId('todo-input');
  await userEvent.clear(input);
  if (title) await userEvent.type(input, title);
  await userEvent.click(screen.getByRole('button', { name: 'Add' }));
}

const titles = () => screen.queryAllByTestId('todo-title').map((el) => el.textContent);

describe('todos page', () => {
  beforeEach(() => render(<TodosPage />));

  it('adds with the button and with Enter, trimming the title', async () => {
    await add('Buy milk');
    await userEvent.type(screen.getByTestId('todo-input'), '  Walk the dog  {Enter}');
    expect(titles()).toEqual(['Buy milk', 'Walk the dog']);
    expect(screen.getByTestId('todo-remaining')).toHaveTextContent('2 items left');
    expect(screen.getByTestId('todo-input')).toHaveValue('');
  });

  it('rejects a blank title, then clears the alert on a valid add', async () => {
    await add('   ');
    expect(screen.getByRole('alert')).toHaveTextContent('Title is required');
    expect(screen.queryAllByTestId('todo-item')).toHaveLength(0);
    await add('Real task');
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('toggles, filters and clears completed', async () => {
    for (const t of ['a', 'b', 'c']) await add(t);
    await userEvent.click(screen.getByRole('checkbox', { name: 'Toggle b' }));
    expect(screen.getAllByTestId('todo-item')[1]).toHaveClass('done');
    expect(screen.getByTestId('todo-remaining')).toHaveTextContent('2 items left');

    await userEvent.click(screen.getByRole('button', { name: 'Active' }));
    expect(screen.getByRole('button', { name: 'Active' })).toHaveAttribute('aria-pressed', 'true');
    expect(titles()).toEqual(['a', 'c']);
    await userEvent.click(screen.getByRole('button', { name: 'Completed' }));
    expect(titles()).toEqual(['b']);
    await userEvent.click(screen.getByRole('button', { name: 'All' }));

    await userEvent.click(screen.getByRole('button', { name: 'Clear completed' }));
    expect(titles()).toEqual(['a', 'c']);
  });

  it('deletes a todo', async () => {
    await add('keep');
    await add('drop');
    await userEvent.click(screen.getByRole('button', { name: 'Delete drop' }));
    expect(titles()).toEqual(['keep']);
    expect(screen.getByTestId('todo-remaining')).toHaveTextContent('1 item left');
  });
});
