/**
 * Regression: Next.js's route announcer is an empty element with
 * role="alert". With it in the page, getByRole('alert') matched two elements
 * on /login and /todos, and "no alert after a valid todo" could never pass.
 * The layout must leave exactly the app's own alerts.
 *
 * @author Animesh Kumar Dubey
 */
import { act, render, screen } from '@testing-library/react';
import { SiteShell } from '@/layout/SiteShell';

jest.mock('next/navigation', () => ({ usePathname: () => '/login' }));

it('leaves no role="alert" on the Next.js route announcer', async () => {
  render(
    <SiteShell>
      <p role="alert">Title is required</p>
    </SiteShell>,
  );
  // What the App Router mounts after hydration: a div in an open shadow root.
  const host = document.createElement('next-route-announcer');
  const announcer = document.createElement('div');
  announcer.id = '__next-route-announcer__';
  announcer.setAttribute('aria-live', 'assertive');
  announcer.setAttribute('role', 'alert');
  host.attachShadow({ mode: 'open' }).appendChild(announcer);
  document.body.appendChild(host);
  await act(async () => {
    await Promise.resolve();
  });
  expect(announcer).not.toHaveAttribute('role');
  expect(screen.getAllByRole('alert')).toHaveLength(1);
  expect(screen.getByRole('alert')).toHaveTextContent('Title is required');
});
