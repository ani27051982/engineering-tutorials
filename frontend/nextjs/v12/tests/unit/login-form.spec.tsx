/**
 * Unit tests for login-form.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { LoginForm } from '@/auth/LoginForm';
import { hardNavigate } from '@/auth/navigation';
import { fakeResponse } from '../helpers/api';

jest.mock('@/auth/navigation', () => ({ hardNavigate: jest.fn() }));

const fetchMock = jest.fn();

beforeEach(() => {
  fetchMock.mockReset();
  global.fetch = fetchMock as unknown as typeof fetch;
  jest.mocked(hardNavigate).mockReset();
});

async function submit(email: string, password: string) {
  if (email) await userEvent.type(screen.getByLabelText('Email'), email);
  if (password) await userEvent.type(screen.getByLabelText('Password'), password);
  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
}

describe('LoginForm', () => {
  it('shows field errors and does not call the server', async () => {
    render(<LoginForm />);
    await submit('not-an-email', 'short');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Enter a valid email');
    expect(screen.getByTestId('password-error')).toHaveTextContent('Password must be at least 8 characters');
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('requires both fields', async () => {
    render(<LoginForm />);
    await submit('', '');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Email is required');
    expect(screen.getByTestId('password-error')).toHaveTextContent('Password is required');
  });

  it('renders no error elements while the fields are valid', async () => {
    fetchMock.mockResolvedValue(fakeResponse(401));
    render(<LoginForm />);
    await submit('demo@example.com', 'WrongPass1');
    expect(screen.queryByTestId('email-error')).not.toBeInTheDocument();
    expect(screen.queryByTestId('password-error')).not.toBeInTheDocument();
  });

  it('shows an alert for wrong credentials', async () => {
    fetchMock.mockResolvedValue(fakeResponse(401));
    render(<LoginForm />);
    await submit('demo@example.com', 'WrongPass1');
    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid email or password');
    expect(hardNavigate).not.toHaveBeenCalled();
  });

  it('posts the credentials as JSON and goes to the dashboard', async () => {
    fetchMock.mockResolvedValue(fakeResponse(200, { user: {} }));
    render(<LoginForm />);
    await submit('demo@example.com', 'Passw0rd!');
    await waitFor(() => expect(hardNavigate).toHaveBeenCalledWith('/dashboard'));
    expect(fetchMock).toHaveBeenCalledWith('/api/login', expect.objectContaining({ method: 'POST' }));
    expect(JSON.parse(fetchMock.mock.calls[0][1].body)).toEqual({ email: 'demo@example.com', password: 'Passw0rd!' });
  });

  it('reports a network failure', async () => {
    fetchMock.mockRejectedValue(new Error('offline'));
    render(<LoginForm />);
    await submit('demo@example.com', 'Passw0rd!');
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not sign in. Try again.');
  });
});
