/**
 * Unit tests for whatsNew.
 *
 * @author Animesh Kumar Dubey
 */
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import React from 'react';
import { ContextDemo } from '../../src/whats-new/demos/ContextDemo';
import { DerivedStateDemo } from '../../src/whats-new/demos/DerivedStateDemo';
import { ErrorBoundaryDemo } from '../../src/whats-new/demos/ErrorBoundaryDemo';
import { FragmentsDemo } from '../../src/whats-new/demos/FragmentsDemo';
import { HooksDemo, useToggle } from '../../src/whats-new/demos/HooksDemo';
import { LazyDemo } from '../../src/whats-new/demos/LazyDemo';
import { MemoDemo } from '../../src/whats-new/demos/MemoDemo';
import { PortalDemo } from '../../src/whats-new/demos/PortalDemo';
import { RefsDemo } from '../../src/whats-new/demos/RefsDemo';
import { WhatsNewPage } from '../../src/whats-new/WhatsNewPage';

describe("What's new in React 16", () => {
  it('renders the heading and one demo per feature', () => {
    render(<WhatsNewPage />);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent("What's new in React 16");
    expect(screen.getAllByTestId('whatsnew-demo')).toHaveLength(9);
  });

  it('fragments: dt/dd pairs sit directly inside the <dl>', async () => {
    const user = userEvent.setup();
    render(<FragmentsDemo />);
    const list = screen.getByTestId('fragments-list');
    expect(Array.from(list.children).map((el) => el.tagName)).toEqual(['DT', 'DD', 'DT', 'DD']);
    await user.click(screen.getByRole('button', { name: 'Show one more term' }));
    expect(list.children).toHaveLength(6);
  });

  it('error boundary: catches the crash and resets', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const user = userEvent.setup();
    render(<ErrorBoundaryDemo />);
    for (let i = 0; i < 3; i++) await user.click(screen.getByRole('button', { name: /Buggy count/ }));
    expect(screen.getByTestId('boundary-error')).toHaveTextContent('I crashed at 3!');
    await user.click(screen.getByRole('button', { name: 'Reset the counter' }));
    expect(screen.getByRole('button', { name: 'Buggy count: 0' })).toBeInTheDocument();
    vi.restoreAllMocks();
  });

  it('portal: the modal lives in <body> but its clicks bubble through the React tree', async () => {
    const user = userEvent.setup();
    const { container } = render(<PortalDemo />);
    await user.click(screen.getByRole('button', { name: 'Open the modal' }));
    const dialog = screen.getByRole('dialog', { name: 'Portal modal' });
    expect(container).not.toContainElement(dialog);
    await user.click(within(dialog).getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    // One click on "Open", one on "Close" inside the portal.
    expect(screen.getByTestId('portal-bubbled')).toHaveTextContent('2');
  });

  it('createRef + forwardRef: the button focuses the inner input', async () => {
    const user = userEvent.setup();
    render(<RefsDemo />);
    await user.click(screen.getByRole('button', { name: 'Focus it through the ref' }));
    expect(screen.getByLabelText('Fancy input')).toHaveFocus();
  });

  it('new context API: Consumer and contextType both follow the Provider', async () => {
    const user = userEvent.setup();
    render(<ContextDemo />);
    expect(screen.getByTestId('theme-consumer')).toHaveTextContent('Consumer sees light');
    await user.click(screen.getByRole('button', { name: 'Toggle theme' }));
    expect(screen.getByTestId('theme-consumer')).toHaveTextContent('Consumer sees dark');
    expect(screen.getByTestId('theme-class')).toHaveTextContent('contextType sees dark');
  });

  it('getDerivedStateFromProps: keeps typing, resets on a new user', async () => {
    const user = userEvent.setup();
    render(<DerivedStateDemo />);
    const input = screen.getByLabelText('Email draft');
    await user.type(input, '!');
    expect(input).toHaveValue('ada@example.com!');
    await user.click(screen.getByRole('button', { name: /Switch user/ }));
    expect(input).toHaveValue('linus@example.com');
  });

  it('React.memo: the memoised child skips the parent re-render', async () => {
    const user = userEvent.setup();
    render(<MemoDemo />);
    const plainBefore = Number(screen.getByTestId('plain-renders').textContent);
    const memoBefore = Number(screen.getByTestId('memo-renders').textContent);
    await user.click(screen.getByRole('button', { name: /Re-render the parent/ }));
    expect(Number(screen.getByTestId('plain-renders').textContent)).toBe(plainBefore + 1);
    expect(Number(screen.getByTestId('memo-renders').textContent)).toBe(memoBefore);
  });

  it('lazy + Suspense: shows the fallback, then the loaded component', async () => {
    const user = userEvent.setup();
    render(<LazyDemo />);
    await user.click(screen.getByRole('button', { name: 'Load the component' }));
    expect(await screen.findByTestId('lazy-greeting')).toHaveTextContent('Hello from a lazily loaded chunk!');
  });

  it('hooks: state, an effect with cleanup, and a custom hook', async () => {
    const user = userEvent.setup();
    document.title = 'before';
    const { unmount } = render(<HooksDemo />);
    expect(screen.getByTestId('hooks-message')).toHaveTextContent('Not clicked yet');
    await user.click(screen.getByRole('button', { name: 'Click me' }));
    await user.click(screen.getByRole('button', { name: 'Toggle loud' }));
    expect(screen.getByTestId('hooks-message')).toHaveTextContent('CLICKED 1 TIME');
    await waitFor(() => expect(document.title).toBe('Clicked 1 time'));
    unmount();
    expect(document.title).toBe('before');
  });

  it('useToggle is an ordinary function that uses hooks', () => {
    let toggle!: () => void;
    function Probe() {
      const [on, flip] = useToggle(true);
      toggle = flip;
      return <span>{on ? 'on' : 'off'}</span>;
    }
    render(<Probe />);
    expect(screen.getByText('on')).toBeInTheDocument();
    act(() => toggle());
    expect(screen.getByText('off')).toBeInTheDocument();
  });
});
