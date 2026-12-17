/**
 * Unit tests for whatsNew.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { EffectTimingDemo } from '../../src/whats-new/demos/EffectTimingDemo';
import { EventDelegationDemo } from '../../src/whats-new/demos/EventDelegationDemo';
import { JsxTransformDemo } from '../../src/whats-new/demos/JsxTransformDemo';
import { NoPoolingDemo } from '../../src/whats-new/demos/NoPoolingDemo';
import { WhatsNewPage } from '../../src/whats-new/WhatsNewPage';

const lines = (testId: string) =>
  within(screen.getByTestId(testId))
    .queryAllByRole('listitem')
    .map((li) => li.textContent);

describe("What's new in React 17", () => {
  it('renders the heading and one demo per feature', () => {
    render(<WhatsNewPage />);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent("What's new in React 17");
    expect(screen.getAllByTestId('whatsnew-demo')).toHaveLength(4);
  });

  it('the new JSX transform: jsx() from react/jsx-runtime builds an element', async () => {
    const user = userEvent.setup();
    render(<JsxTransformDemo />);
    await user.click(screen.getByRole('button', { name: 'Call jsx() by hand' }));
    const strong = within(screen.getByTestId('jsx-output')).getByText('Built with jsx() from react/jsx-runtime');
    expect(strong.tagName).toBe('STRONG');
    expect(strong).toHaveClass('hi');
  });

  it('root delegation: stopPropagation in a nested root stops every outer listener', async () => {
    const user = userEvent.setup();
    render(<EventDelegationDemo />);
    await user.click(await screen.findByRole('button', { name: 'Click the inner app' }));
    await waitFor(() => expect(lines('delegation-log')).toEqual(['inner root: button onClick']));
  });

  it('without stopPropagation the click bubbles: inner root, native listener, outer root', async () => {
    const user = userEvent.setup();
    render(<EventDelegationDemo />);
    await user.click(screen.getByRole('checkbox', { name: /stopPropagation/ }));
    await user.click(await screen.findByRole('button', { name: 'Click the inner app' }));
    await waitFor(() =>
      expect(lines('delegation-log')).toEqual([
        'inner root: button onClick',
        'native listener on the wrapper',
        'outer root: onClick',
      ]),
    );
  });

  it('no event pooling: the event can be read after the handler returned', async () => {
    const user = userEvent.setup();
    render(<NoPoolingDemo />);
    await user.type(screen.getByLabelText('Type something'), 'abc');
    await waitFor(() => expect(screen.getByTestId('pooling-echo')).toHaveTextContent('abc'));
  });

  it('effect cleanup runs after the commit, not during it', async () => {
    const user = userEvent.setup();
    render(<EffectTimingDemo />);
    await user.click(screen.getByRole('button', { name: 'Remove the child' }));
    await waitFor(() =>
      expect(lines('effect-log')).toEqual(['parent: commit finished (layout effect)', 'child: useEffect cleanup']),
    );
    expect(screen.queryByText('The child is mounted.')).not.toBeInTheDocument();
  });
});
