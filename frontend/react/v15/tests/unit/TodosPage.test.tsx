/**
 * Unit tests for TodosPage.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import { screen, within } from '@testing-library/dom';
import { render } from '../helpers/render';
import userEvent from '@testing-library/user-event';
import { TodosPage } from '../../src/todos/TodosPage';

async function setup(...titles: string[]) {
  const user = userEvent.setup();
  render(<TodosPage />);
  for (const title of titles) {
    await user.type(screen.getByTestId('todo-input'), title);
    await user.click(screen.getByRole('button', { name: 'Add' }));
  }
  return user;
}

const titles = () => screen.queryAllByTestId('todo-title').map((el) => el.textContent);

describe('TodosPage', () => {
  it('adds a trimmed todo with Enter and clears the input', async () => {
    const user = userEvent.setup();
    render(<TodosPage />);
    await user.type(screen.getByRole('textbox', { name: 'New todo' }), '  Walk the dog  {Enter}');
    expect(titles()).toEqual(['Walk the dog']);
    expect(screen.getByTestId('todo-input')).toHaveValue('');
    expect(screen.getByTestId('todo-remaining')).toHaveTextContent('1 item left');
  });

  it('shows the validation message for a blank title and adds nothing', async () => {
    const user = await setup();
    await user.type(screen.getByTestId('todo-input'), '   ');
    await user.click(screen.getByRole('button', { name: 'Add' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Title is required');
    expect(screen.queryAllByTestId('todo-item')).toHaveLength(0);
    await user.type(screen.getByTestId('todo-input'), 'Real task{Enter}');
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('toggles a todo and marks its row as done', async () => {
    const user = await setup('a', 'b');
    await user.click(screen.getByRole('checkbox', { name: 'Toggle b' }));
    expect(screen.getAllByTestId('todo-item')[1]).toHaveClass('done');
    expect(screen.getByTestId('todo-remaining')).toHaveTextContent('1 item left');
  });

  it('filters with aria-pressed buttons', async () => {
    const user = await setup('a', 'b', 'c');
    await user.click(screen.getByRole('checkbox', { name: 'Toggle b' }));
    await user.click(screen.getByRole('button', { name: 'Active' }));
    expect(screen.getByRole('button', { name: 'Active' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('button', { name: 'All' })).toHaveAttribute('aria-pressed', 'false');
    expect(titles()).toEqual(['a', 'c']);
    await user.click(screen.getByRole('button', { name: 'Completed' }));
    expect(titles()).toEqual(['b']);
  });

  it('deletes one todo and clears completed ones', async () => {
    const user = await setup('keep', 'drop', 'done');
    const row = screen.getAllByTestId('todo-item')[1];
    await user.click(within(row).getByRole('button', { name: 'Delete drop' }));
    await user.click(screen.getByRole('checkbox', { name: 'Toggle done' }));
    await user.click(screen.getByRole('button', { name: 'Clear completed' }));
    expect(titles()).toEqual(['keep']);
  });
});
