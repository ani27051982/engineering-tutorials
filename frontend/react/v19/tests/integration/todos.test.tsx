/**
 * Integration tests for todos.
 *
 * @author Animesh Kumar Dubey
 */
import { screen, waitFor } from '@testing-library/react';
import { renderApp } from '../helpers/renderApp';

const titles = () => screen.queryAllByTestId('todo-title').map((el) => el.textContent);

describe('todos journey', () => {
  it('adds, toggles, filters, deletes and clears, then forgets everything on leaving', async () => {
    const { user } = await renderApp('/todos');
    const input = screen.getByTestId('todo-input');
    for (const t of ['a', 'b', 'c']) await user.type(input, `${t}{Enter}`);
    // Each add is saved by a (fake, 200 ms) server; wait for the real todos.
    await waitFor(() => expect(screen.getByRole('checkbox', { name: 'Toggle c' })).toBeEnabled());
    await user.click(screen.getByRole('checkbox', { name: 'Toggle b' }));
    expect(screen.getByTestId('todo-remaining')).toHaveTextContent('2 items left');

    await user.click(screen.getByRole('button', { name: 'Completed' }));
    expect(titles()).toEqual(['b']);
    await user.click(screen.getByRole('button', { name: 'All' }));
    await user.click(screen.getByRole('button', { name: 'Clear completed' }));
    await user.click(screen.getByRole('button', { name: 'Delete c' }));
    expect(titles()).toEqual(['a']);
    expect(screen.getByTestId('todo-remaining')).toHaveTextContent('1 item left');

    // State lives in the page component: navigating away and back starts empty.
    await user.click(screen.getByRole('link', { name: 'Home' }));
    await user.click(screen.getAllByRole('link', { name: 'Todos' })[0]);
    expect(await screen.findByRole('heading', { name: 'Todos' })).toBeInTheDocument();
    expect(titles()).toEqual([]);
  });
});
