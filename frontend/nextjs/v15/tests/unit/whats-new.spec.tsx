/**
 * Unit tests for whats-new.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { register } from '@/instrumentation';
import { shout } from '@/whats-new/actions';
import { AfterDemo } from '@/whats-new/AfterDemo';
import { GreetingDemo } from '@/whats-new/GreetingDemo';
import { InstrumentationDemo } from '@/whats-new/InstrumentationDemo';
import { clearEvents, recentEvents, recordEvent } from '@/whats-new/server-log';
import { ShoutForm } from '@/whats-new/ShoutForm';
import { TIME_URL, TimeDemo } from '@/whats-new/TimeDemo';
import { WhatsNew } from '@/whats-new/WhatsNew';
import { resetServerStarted, serverStartedAt } from '@/server/started';

beforeEach(() => {
  clearEvents();
  resetServerStarted();
});

describe("What's new", () => {
  it('has a section per feature and a demo for each runnable one', () => {
    render(<WhatsNew />);
    expect(screen.getAllByRole('heading', { level: 2 })).toHaveLength(6);
    expect(screen.getAllByTestId('whatsnew-demo')).toHaveLength(5);
  });

  it('shout validates and answers through useActionState, with isPending on the button', async () => {
    expect(await shout({ message: null, error: null }, new FormData())).toEqual({ message: null, error: 'Type something first' });
    let finish: () => void = () => undefined;
    const slow = (state: Parameters<typeof shout>[0], data: FormData) =>
      new Promise<void>((resolve) => (finish = resolve)).then(() => shout(state, data));
    render(<ShoutForm action={slow} />);
    await userEvent.type(screen.getByLabelText('Something to shout'), 'hello');
    await userEvent.click(screen.getByRole('button', { name: 'Shout on the server' }));
    expect(await screen.findByRole('button', { name: 'Shouting…' })).toBeDisabled();
    finish();
    expect(await screen.findByTestId('shout-result')).toHaveTextContent('HELLO!');
  });

  it('GreetingDemo greets from the awaited search param, inside a next/form GET form', () => {
    const { rerender } = render(<GreetingDemo name={undefined} />);
    expect(screen.getByTestId('greeting')).toHaveTextContent('Nobody greeted yet.');
    expect(screen.getByLabelText('Your name').closest('form')).toHaveAttribute('action', '/whats-new');
    rerender(<GreetingDemo name="  Ada " />);
    expect(screen.getByTestId('greeting')).toHaveTextContent('Hello, Ada!');
  });

  it('TimeDemo calls the uncached GET route handler on every click', async () => {
    const answers = ['2026-01-01T00:00:00.000Z', '2026-01-01T00:00:01.000Z'];
    const fetchMock = jest.spyOn(global, 'fetch').mockImplementation(async () => Response.json({ now: answers.shift() }));
    render(<TimeDemo />);
    await userEvent.click(screen.getByRole('button', { name: 'Ask the server for the time' }));
    await userEvent.click(screen.getByRole('button', { name: 'Ask the server for the time' }));
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(fetchMock).toHaveBeenCalledWith(TIME_URL);
    expect(screen.getByTestId('server-times').textContent).toBe('2026-01-01T00:00:01.000Z2026-01-01T00:00:00.000Z');
    fetchMock.mockRestore();
  });

  it('AfterDemo lists what after() logged, newest first, keeping five', () => {
    render(<AfterDemo />);
    expect(screen.getByTestId('after-empty')).toBeInTheDocument();
    for (let i = 0; i < 6; i++) recordEvent(i === 5 ? 'sign-in' : 'visit', new Date(Date.UTC(2026, 0, 1, 0, 0, i)));
    expect(recentEvents()).toHaveLength(5);
    render(<AfterDemo />);
    expect(screen.getByTestId('after-events').firstChild).toHaveTextContent('sign-in at 2026-01-01T00:00:05.000Z');
  });

  it('register() records the start time once, in the Node.js runtime only', () => {
    const runtime = process.env.NEXT_RUNTIME;
    process.env.NEXT_RUNTIME = 'edge';
    register();
    expect(serverStartedAt()).toBeNull();
    process.env.NEXT_RUNTIME = 'nodejs';
    register();
    const first = serverStartedAt();
    register();
    expect(serverStartedAt()).toBe(first);
    process.env.NEXT_RUNTIME = runtime;
    render(<InstrumentationDemo />);
    expect(screen.getByTestId('server-started')).toHaveTextContent(`This server started at ${first}`);
  });
});
