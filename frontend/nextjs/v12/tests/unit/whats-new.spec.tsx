/**
 * Unit tests for whats-new.
 *
 * @author Animesh Kumar Dubey
 */
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { FutureImageDemo } from '@/whats-new/FutureImageDemo';
import { MiddlewareDemo } from '@/whats-new/MiddlewareDemo';
import { OnDemandIsrDemo } from '@/whats-new/OnDemandIsrDemo';
import { TransitionDemo } from '@/whats-new/TransitionDemo';
import { WhatsNew } from '@/whats-new/WhatsNew';
import { fakeResponse } from '../helpers/api';

const fetchMock = jest.fn();
beforeEach(() => {
  fetchMock.mockReset();
  global.fetch = fetchMock as unknown as typeof fetch;
});

describe("What's new", () => {
  it('renders a section per feature and a demo for each runnable one', () => {
    render(<WhatsNew />);
    expect(screen.getAllByRole('heading', { level: 2 }).map((h) => h.textContent)).toEqual([
      'Middleware',
      'React 18 support',
      'next/future/image',
      'On-demand ISR',
      'The SWC compiler',
    ]);
    expect(screen.getAllByTestId('whatsnew-demo')).toHaveLength(4);
  });

  it('MiddlewareDemo shows the header added by middleware', async () => {
    fetchMock.mockResolvedValue(fakeResponse(200, { message: 'Hello from an API route' }, { 'x-handled-by': 'middleware' }));
    render(<MiddlewareDemo />);
    await userEvent.click(screen.getByRole('button'));
    expect(await screen.findByTestId('middleware-result')).toHaveTextContent(
      'Hello from an API route (x-handled-by: middleware)',
    );
    expect(fetchMock).toHaveBeenCalledWith('/api/middleware-demo');
  });

  it('TransitionDemo filters 5,000 numbers in a transition', async () => {
    render(<TransitionDemo />);
    expect(screen.getByTestId('transition-count')).toHaveTextContent('5000 of 5000 numbers match');
    fireEvent.change(screen.getByLabelText('Numbers containing'), { target: { value: '4999' } });
    await waitFor(() => expect(screen.getByTestId('transition-count')).toHaveTextContent('1 of 5000 numbers match'));
  });

  it('FutureImageDemo renders one <img> and resizes it', async () => {
    const { container } = render(<FutureImageDemo />);
    const img = screen.getByRole('img', { name: 'A kite' });
    expect(img.parentElement?.tagName).toBe('DIV'); // no wrapper <span> as in the old next/image
    expect(img).toHaveAttribute('loading', 'lazy');
    expect(img).toHaveAttribute('width', '96');
    await userEvent.click(screen.getByRole('button', { name: 'Shrink' }));
    expect(img).toHaveAttribute('width', '48');
    expect(container.querySelectorAll('img')).toHaveLength(1);
  });

  it('OnDemandIsrDemo revalidates and reads the stamp from the static page', async () => {
    fetchMock.mockImplementation(async (url: string) =>
      url === '/api/revalidate'
        ? fakeResponse(200, { revalidated: true })
        : fakeResponse(200, '<html><body><time data-testid="isr-generated-at">2026-01-01T00:00:00.000Z</time></body></html>'),
    );
    render(<OnDemandIsrDemo />);
    await userEvent.click(screen.getByRole('button', { name: 'Revalidate it now' }));
    expect(await screen.findByTestId('isr-stamp')).toHaveTextContent('2026-01-01T00:00:00.000Z');
    expect(screen.getByTestId('isr-status')).toHaveTextContent('Regenerated');
    expect(fetchMock).toHaveBeenCalledWith('/api/revalidate', { method: 'POST' });
  });

  it('OnDemandIsrDemo says so when the revalidation request fails', async () => {
    fetchMock.mockImplementation(async (url: string) => {
      if (url === '/api/revalidate') throw new Error('offline');
      return fakeResponse(200, '<time data-testid="isr-generated-at">2026-01-01T00:00:00.000Z</time>');
    });
    render(<OnDemandIsrDemo />);
    await userEvent.click(screen.getByRole('button', { name: 'Revalidate it now' }));
    expect(await screen.findByTestId('isr-status')).toHaveTextContent('Revalidation failed');
  });
});
