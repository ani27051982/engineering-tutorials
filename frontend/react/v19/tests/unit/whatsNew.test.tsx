/**
 * Unit tests for whatsNew.
 *
 * @author Animesh Kumar Dubey
 */
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { StrictMode } from 'react';
import { ActionsDemo } from '../../src/whats-new/demos/ActionsDemo';
import { ActivityDemo } from '../../src/whats-new/demos/ActivityDemo';
import { ContextDemo } from '../../src/whats-new/demos/ContextDemo';
import { EffectEventDemo } from '../../src/whats-new/demos/EffectEventDemo';
import { MetadataDemo } from '../../src/whats-new/demos/MetadataDemo';
import { OptimisticDemo } from '../../src/whats-new/demos/OptimisticDemo';
import { RefsDemo } from '../../src/whats-new/demos/RefsDemo';
import { UsePromiseDemo } from '../../src/whats-new/demos/UsePromiseDemo';
import { WhatsNewPage } from '../../src/whats-new/WhatsNewPage';

const lines = (testId: string) =>
  within(screen.getByTestId(testId))
    .queryAllByRole('listitem')
    .map((li) => li.textContent);

describe("What's new in React 19", () => {
  it('renders the heading, its <title> and one demo per feature', () => {
    render(<WhatsNewPage />);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent("What's new in React 19");
    expect(screen.getAllByTestId('whatsnew-demo')).toHaveLength(8);
    expect(document.title).toBe("What's new · React 19 tutorial");
  });

  it('actions: useActionState saves, useFormStatus shows pending, errors come back as state', async () => {
    const user = userEvent.setup();
    // 300 ms (the demo's default) leaves a pending window wide enough to see on
    // a slow CI runner; with 20 ms the save could finish before the check ran.
    render(<ActionsDemo delayMs={300} />);
    await user.type(screen.getByLabelText('New name'), 'Grace');
    await user.click(screen.getByRole('button', { name: 'Save name' }));
    // Check the label and the disabled state on the same render.
    await waitFor(() => expect(screen.getByRole('button', { name: 'Saving…' })).toBeDisabled());
    await waitFor(() => expect(screen.getByTestId('actions-name')).toHaveTextContent('Grace'));
    expect(screen.getByLabelText('New name')).toHaveValue(''); // React reset the form
    await user.click(screen.getByRole('button', { name: 'Save name' }));
    expect(await screen.findByText('Name cannot be blank')).toBeInTheDocument();
    expect(screen.getByTestId('actions-name')).toHaveTextContent('Grace');
  });

  it('useOptimistic: the count goes up at once and stays when the server agrees', async () => {
    const user = userEvent.setup();
    render(<OptimisticDemo delayMs={20} />);
    await user.click(screen.getByRole('button', { name: /Like/ }));
    expect(screen.getByTestId('optimistic-likes')).toHaveTextContent('11');
    // Let the fake server answer inside act, so React commits the result.
    await act(async () => new Promise((r) => setTimeout(r, 40)));
    expect(screen.getByTestId('optimistic-likes')).toHaveTextContent('11');
  });

  it('useOptimistic: the count rolls back when the server fails', async () => {
    const user = userEvent.setup();
    // 300 ms, so the optimistic value is still up when it is checked on a slow machine.
    render(<OptimisticDemo delayMs={300} />);
    await user.click(screen.getByRole('checkbox', { name: 'Make the server fail' }));
    await user.click(screen.getByRole('button', { name: /Like/ }));
    expect(screen.getByTestId('optimistic-likes')).toHaveTextContent('11');
    expect(await screen.findByText(/rolled back/)).toBeInTheDocument();
    expect(screen.getByTestId('optimistic-likes')).toHaveTextContent('10');
  });

  it('use(promise): Suspense fallback first, then the value', async () => {
    // Long enough that the fallback is still up after act() returns, even on a
    // busy machine or under coverage instrumentation.
    render(<UsePromiseDemo delayMs={500} />);
    // A plain awaited act (not user-event): the click creates a promise that
    // suspends, and React 19 wants suspending work inside an awaited act.
    await act(async () => screen.getByRole('button', { name: 'Fetch a quote' }).click());
    expect(screen.getByText('Loading the quote…')).toBeInTheDocument();
    expect(await screen.findByTestId('quote', {}, { timeout: 5000 })).toHaveTextContent('Make it work, make it right, make it fast.');
  });

  it('context as a provider; use(Context) after an early return', async () => {
    const user = userEvent.setup();
    render(<ContextDemo />);
    expect(screen.getByTestId('theme-badge')).toHaveTextContent('theme: light');
    await user.click(screen.getByRole('button', { name: 'Toggle theme' }));
    expect(screen.getByTestId('theme-badge')).toHaveTextContent('theme: dark');
    await user.click(screen.getByRole('button', { name: 'Hide badge' }));
    expect(screen.getByTestId('theme-badge')).toHaveTextContent('hidden');
  });

  it('ref as a prop: the parent focuses the input inside NameInput', async () => {
    const user = userEvent.setup();
    render(<RefsDemo />);
    await user.click(screen.getByRole('button', { name: 'Focus through the ref prop' }));
    expect(screen.getByLabelText('Name')).toHaveFocus();
  });

  it('ref cleanup: the function returned by a callback ref runs on removal', async () => {
    const user = userEvent.setup();
    render(<RefsDemo />);
    expect(lines('ref-log')).toEqual(['attached to <div>']);
    await user.click(screen.getByRole('button', { name: 'Remove the box' }));
    expect(lines('ref-log')).toEqual(['attached to <div>', 'cleanup ran']);
  });

  it('StrictMode re-attaches refs once on mount in development', () => {
    render(
      <StrictMode>
        <RefsDemo />
      </StrictMode>,
    );
    expect(lines('ref-log')).toEqual(['attached to <div>', 'cleanup ran', 'attached to <div>']);
  });

  it('document metadata: <title> and <meta> are hoisted into <head>', async () => {
    const user = userEvent.setup();
    const { container } = render(<MetadataDemo />);
    await user.click(screen.getByRole('button', { name: 'Change the page title' }));
    expect(document.title).toBe('Clicked 1 times · React 19 tutorial');
    expect(document.head.querySelector('meta[name="description"]')).toHaveAttribute(
      'content',
      'The metadata demo was clicked 1 times',
    );
    expect(container.querySelector('title')).toBeNull();
  });

  it('<Activity>: a hidden tab keeps its state', async () => {
    const user = userEvent.setup();
    render(<ActivityDemo />);
    await user.click(screen.getByRole('button', { name: /Hidden-tab counter/ }));
    await user.click(screen.getByRole('button', { name: /Hidden-tab counter/ }));
    await user.click(screen.getByRole('button', { name: 'Other tab' }));
    expect(screen.getByText('The counter is hidden, not unmounted.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Counter tab' }));
    expect(screen.getByTestId('activity-count')).toHaveTextContent('2');
  });

  it('useEffectEvent: the interval reads the latest step without restarting', async () => {
    vi.useFakeTimers();
    try {
      render(<EffectEventDemo intervalMs={100} />);
      act(() => screen.getByRole('button', { name: 'Start the timer' }).click());
      act(() => {
        vi.advanceTimersByTime(200);
      });
      expect(screen.getByTestId('effect-event-total')).toHaveTextContent('2');
      const step = screen.getByLabelText('Step') as HTMLInputElement;
      act(() => {
        // Set the value the way React's onChange listens for it.
        const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!;
        setter.call(step, '5');
        step.dispatchEvent(new Event('input', { bubbles: true }));
      });
      act(() => {
        vi.advanceTimersByTime(100);
      });
      expect(screen.getByTestId('effect-event-total')).toHaveTextContent('7');
    } finally {
      vi.useRealTimers();
    }
  });
});
