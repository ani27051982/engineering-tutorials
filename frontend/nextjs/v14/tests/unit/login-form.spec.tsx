/**
 * Unit tests for login-form.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { SignInState } from '@/auth/actions';
import { LoginForm } from '@/auth/LoginForm';

type Action = (state: SignInState, formData: FormData) => Promise<SignInState>;

function setup(result: SignInState = { error: null, fieldErrors: null }) {
  const action = jest.fn<ReturnType<Action>, Parameters<Action>>(async () => result);
  render(<LoginForm action={action} />);
  return action;
}

async function submit(email: string, password: string) {
  if (email) await userEvent.type(screen.getByLabelText('Email'), email);
  if (password) await userEvent.type(screen.getByLabelText('Password'), password);
  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
}

describe('LoginForm (Server Action + useFormState)', () => {
  it('shows field errors and never starts the action', async () => {
    const action = setup();
    await submit('not-an-email', 'short');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Enter a valid email');
    expect(screen.getByTestId('password-error')).toHaveTextContent('Password must be at least 8 characters');
    expect(action).not.toHaveBeenCalled();
  });

  it('requires both fields', async () => {
    setup();
    await submit('', '');
    expect(screen.getByTestId('email-error')).toHaveTextContent('Email is required');
    expect(screen.getByTestId('password-error')).toHaveTextContent('Password is required');
  });

  it('passes the form data to the action and shows its error in an alert', async () => {
    const action = setup({ error: 'Invalid email or password', fieldErrors: null });
    await submit('demo@example.com', 'WrongPass1');
    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid email or password');
    const [previous, data] = action.mock.calls[0];
    expect(previous).toEqual({ error: null, fieldErrors: null });
    expect(data.get('email')).toBe('demo@example.com');
    expect(data.get('password')).toBe('WrongPass1');
    expect(screen.queryByTestId('email-error')).not.toBeInTheDocument();
  });

  it('shows field errors returned by the server', async () => {
    setup({ error: null, fieldErrors: { email: 'Enter a valid email', password: null } });
    await submit('demo@example.com', 'Passw0rd!');
    expect(await screen.findByTestId('email-error')).toHaveTextContent('Enter a valid email');
  });

  it('disables the button while the action runs (useFormStatus)', async () => {
    let finish: (state: SignInState) => void = () => undefined;
    render(<LoginForm action={() => new Promise((resolve) => (finish = resolve))} />);
    await submit('demo@example.com', 'Passw0rd!');
    await waitFor(() => expect(screen.getByRole('button', { name: 'Sign in' })).toBeDisabled());
    finish({ error: 'Invalid email or password', fieldErrors: null });
    await waitFor(() => expect(screen.getByRole('button', { name: 'Sign in' })).toBeEnabled());
  });

  it('sends what was typed before hydration, not the empty state', async () => {
    const action = jest.fn<ReturnType<Action>, Parameters<Action>>(async () => ({
      error: 'Invalid email or password',
      fieldErrors: null,
    }));
    // The server HTML is on screen and a password manager fills it in; React comes later.
    const container = document.body.appendChild(document.createElement('div'));
    container.innerHTML =
      '<form class="stack" novalidate=""><div class="field"><label for="login-email">Email</label>' +
      '<input id="login-email" type="email" autocomplete="username" name="email" value=""></div>' +
      '<div class="field"><label for="login-password">Password</label>' +
      '<input id="login-password" type="password" autocomplete="current-password" name="password" value=""></div>' +
      '<button type="submit">Sign in</button></form>';
    screen.getByLabelText<HTMLInputElement>('Email').value = 'demo@example.com';
    screen.getByLabelText<HTMLInputElement>('Password').value = 'WrongPass1';
    render(<LoginForm action={action} />, { container, hydrate: true });

    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid email or password');
    expect(action.mock.calls[0][1].get('email')).toBe('demo@example.com');
    expect(screen.queryByTestId('email-error')).not.toBeInTheDocument();
    expect(screen.getByLabelText('Email')).toHaveValue('demo@example.com');
  });
});
