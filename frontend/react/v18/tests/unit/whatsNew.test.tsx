/**
 * Unit tests for whatsNew.
 *
 * @author Animesh Kumar Dubey
 */
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { BatchingDemo } from '../../src/whats-new/demos/BatchingDemo';
import { DeferredValueDemo } from '../../src/whats-new/demos/DeferredValueDemo';
import { createCounterStore, ExternalStoreDemo } from '../../src/whats-new/demos/ExternalStoreDemo';
import { StrictEffectsDemo } from '../../src/whats-new/demos/StrictEffectsDemo';
import { TransitionDemo } from '../../src/whats-new/demos/TransitionDemo';
import { UseIdDemo } from '../../src/whats-new/demos/UseIdDemo';
import { WhatsNewPage } from '../../src/whats-new/WhatsNewPage';

const commits = () => Number(screen.getByTestId('batching-commits').textContent);

describe("What's new in React 18", () => {
  it('renders the heading and one demo per feature', () => {
    render(<WhatsNewPage />);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent("What's new in React 18");
    expect(screen.getAllByTestId('whatsnew-demo')).toHaveLength(6);
  });

  it('automatic batching: two updates in a timeout commit once', async () => {
    const user = userEvent.setup();
    render(<BatchingDemo />);
    const before = commits();
    await user.click(screen.getByRole('button', { name: 'Two updates in a timeout' }));
    await waitFor(() => expect(screen.getByTestId('batching-count')).toHaveTextContent('1'));
    expect(commits()).toBe(before + 1);
  });

  it('flushSync opts out: the same two updates commit twice', async () => {
    const user = userEvent.setup();
    render(<BatchingDemo />);
    const before = commits();
    await user.click(screen.getByRole('button', { name: 'Same, with flushSync' }));
    await waitFor(() => expect(screen.getByTestId('batching-count')).toHaveTextContent('1'));
    expect(commits()).toBe(before + 2);
  });

  it('useTransition switches to the slow tab', async () => {
    const user = userEvent.setup();
    render(<TransitionDemo rowDelayMs={0} />);
    await user.click(screen.getByRole('button', { name: 'Posts' }));
    await waitFor(() => expect(screen.getByTestId('transition-posts').children).toHaveLength(100));
    expect(screen.getByRole('button', { name: 'Posts' })).toHaveAttribute('aria-pressed', 'true');
  });

  it('useTransition is interruptible: a click during the slow render abandons it', async () => {
    // act() renders everything in one go, which would hide what this test is
    // about, so switch React's test mode off and let its scheduler slice the work.
    const env = globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean };
    render(<TransitionDemo rowDelayMs={10} />); // 100 rows: at least 1,000 ms of rendering
    env.IS_REACT_ACT_ENVIRONMENT = false;
    try {
      const clicked = performance.now();
      screen.getByRole('button', { name: 'Posts' }).click();
      await new Promise((r) => setTimeout(r, 50));
      // The timer ran long before the rows were done: React pauses between
      // components, so the page still answers while it renders.
      expect(performance.now() - clicked).toBeLessThan(1000);
      expect(screen.getByText(/Loading/)).toBeInTheDocument();
      expect(screen.queryByTestId('transition-posts')).not.toBeInTheDocument();
      screen.getByRole('button', { name: 'Contact' }).click();
      const seen: Element[] = [];
      const observer = new MutationObserver(() => seen.push(...document.querySelectorAll('[data-testid="transition-posts"]')));
      observer.observe(document.body, { childList: true, subtree: true });
      expect(await screen.findByText(/another fast tab/, {}, { timeout: 5000 })).toBeInTheDocument();
      observer.disconnect();
      expect(seen).toEqual([]); // the half-done Posts tab never reached the screen
    } finally {
      env.IS_REACT_ACT_ENVIRONMENT = true;
    }
  });

  it('useDeferredValue: the results catch up with the input', async () => {
    const user = userEvent.setup();
    render(<DeferredValueDemo />);
    expect(screen.getByTestId('deferred-count')).toHaveTextContent('300');
    await user.type(screen.getByLabelText('Filter items'), 'item 29');
    await waitFor(() => expect(screen.getByTestId('deferred-count')).toHaveTextContent('11'));
  });

  it('useId gives two copies of a component different ids', () => {
    render(<UseIdDemo />);
    const first = screen.getByLabelText('First name');
    const last = screen.getByLabelText('Last name');
    expect(first.id).not.toBe(last.id);
  });

  it('useSyncExternalStore keeps every reader in sync', async () => {
    const user = userEvent.setup();
    render(<ExternalStoreDemo store={createCounterStore(5)} />);
    await user.click(screen.getByRole('button', { name: 'Increment the store' }));
    expect(screen.getAllByTestId('store-value').map((el) => el.textContent)).toEqual(['6', '6']);
  });

  it('useSyncExternalStore also sees changes made outside React', () => {
    const store = createCounterStore();
    render(<ExternalStoreDemo store={store} />);
    act(() => store.increment());
    expect(screen.getAllByTestId('store-value').map((el) => el.textContent)).toEqual(['1', '1']);
  });

  it('StrictMode mounts, cleans up and mounts again in development', async () => {
    const user = userEvent.setup();
    render(<StrictEffectsDemo />);
    await user.click(screen.getByRole('button', { name: 'Mount the probe' }));
    const log = within(screen.getByTestId('strict-log'));
    expect(log.getAllByRole('listitem').map((li) => li.textContent)).toEqual([
      'effect set up',
      'effect cleaned up',
      'effect set up',
    ]);
  });
});
