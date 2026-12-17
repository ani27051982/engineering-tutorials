/**
 * Unit tests for whats-new.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useRouter } from 'next/navigation';
import { Counter } from '@/whats-new/Counter';
import { ImageDemo } from '@/whats-new/ImageDemo';
import { MetadataDemo } from '@/whats-new/MetadataDemo';
import { RefreshButton } from '@/whats-new/RefreshButton';
import { RouteHandlerDemo } from '@/whats-new/RouteHandlerDemo';
import { ServerTime } from '@/whats-new/ServerTime';
import { SlowServerData } from '@/whats-new/SlowServerData';
import { fakeResponse } from '../helpers/api';

jest.mock('next/navigation', () => ({ useRouter: jest.fn() }));

describe("What's new demos", () => {
  it('ServerTime renders an ISO timestamp', () => {
    render(<ServerTime />);
    expect(screen.getByTestId('server-time').textContent).toMatch(/^\d{4}-\d\d-\d\dT/);
  });

  it('Counter counts clicks', async () => {
    render(<Counter />);
    await userEvent.click(screen.getByRole('button'));
    await userEvent.click(screen.getByRole('button'));
    expect(screen.getByRole('button')).toHaveTextContent('Clicked 2 times');
  });

  it('RefreshButton asks the router to re-render the server parts', async () => {
    const refresh = jest.fn();
    jest.mocked(useRouter).mockReturnValue({ refresh } as unknown as ReturnType<typeof useRouter>);
    render(<RefreshButton />);
    await userEvent.click(screen.getByRole('button'));
    expect(refresh).toHaveBeenCalled();
  });

  it('SlowServerData resolves after its delay (an async Server Component is an async function)', async () => {
    render(await SlowServerData({ delayMs: 20 }));
    expect(screen.getByTestId('streamed')).toHaveTextContent(/Streamed in after \d+ ms/);
  });

  it('RouteHandlerDemo shows both handlers’ answers', async () => {
    global.fetch = jest.fn(async (url: string) =>
      fakeResponse(200, { time: url.includes('static') ? 'build-time' : 'request-time' }),
    ) as unknown as typeof fetch;
    render(<RouteHandlerDemo />);
    await userEvent.click(screen.getByRole('button'));
    expect(await screen.findByTestId('static-time')).toHaveTextContent('build-time');
    expect(screen.getByTestId('dynamic-time')).toHaveTextContent('request-time');
  });

  it('ImageDemo renders a single lazy <img> and resizes it', async () => {
    render(<ImageDemo />);
    const img = screen.getByRole('img', { name: 'A kite' });
    expect(img).toHaveAttribute('loading', 'lazy');
    expect(img.parentElement?.tagName).toBe('DIV');
    await userEvent.click(screen.getByRole('button', { name: 'Shrink' }));
    expect(img).toHaveAttribute('width', '48');
  });

  it('MetadataDemo reads document.title', async () => {
    document.title = "What's new · Next.js 13 tutorial";
    render(<MetadataDemo />);
    await userEvent.click(screen.getByRole('button'));
    expect(screen.getByTestId('document-title')).toHaveTextContent("What's new · Next.js 13 tutorial");
  });
});
