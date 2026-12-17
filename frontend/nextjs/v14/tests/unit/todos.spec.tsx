/**
 * Unit tests for todos.
 *
 * @author Animesh Kumar Dubey
 */
import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { TodoApp } from '@/todos/TodoApp';
import { TodoFilters } from '@/todos/TodoFilters';
import { TodoItem } from '@/todos/TodoItem';

describe('TodoItem', () => {
  it('renders the title, a labelled checkbox and a delete button', () => {
    const onToggle = jest.fn();
    const onDelete = jest.fn();
    render(<TodoItem todo={{ id: 7, title: 'Write tests', done: true }} onToggle={onToggle} onDelete={onDelete} />);
    expect(screen.getByTestId('todo-item')).toHaveClass('done');
    fireEvent.click(screen.getByRole('checkbox', { name: 'Toggle Write tests' }));
    fireEvent.click(screen.getByRole('button', { name: 'Delete Write tests' }));
    expect(onToggle).toHaveBeenCalledWith(7);
    expect(onDelete).toHaveBeenCalledWith(7);
  });
});

describe('TodoFilters', () => {
  it('marks the selected filter with aria-pressed and reports clicks', () => {
    const onChange = jest.fn();
    render(<TodoFilters value="active" onChange={onChange} />);
    expect(screen.getByRole('button', { name: 'Active' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('button', { name: 'All' })).toHaveAttribute('aria-pressed', 'false');
    fireEvent.click(screen.getByRole('button', { name: 'Completed' }));
    expect(onChange).toHaveBeenCalledWith('completed');
  });
});

describe('TodoApp', () => {
  it('starts empty', () => {
    render(<TodoApp />);
    expect(screen.queryAllByTestId('todo-item')).toHaveLength(0);
    expect(screen.getByTestId('todo-remaining')).toHaveTextContent('0 items left');
  });

  it('shows the validation message for a too long title', async () => {
    render(<TodoApp />);
    fireEvent.change(screen.getByTestId('todo-input'), { target: { value: 'x'.repeat(101) } });
    await userEvent.click(screen.getByRole('button', { name: 'Add' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Title must be 100 characters or fewer');
    expect(screen.queryAllByTestId('todo-item')).toHaveLength(0);
  });
});
