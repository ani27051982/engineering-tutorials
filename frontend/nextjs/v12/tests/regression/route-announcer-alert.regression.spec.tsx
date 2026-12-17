/**
 * Regression: Next.js's route announcer is an empty element with
 * role="alert". With it in the page, getByRole('alert') matched two elements
 * on /login and /todos, and "no alert after a valid todo" could never pass.
 * The layout must leave exactly the app's own alerts.
 *
 * @author Animesh Kumar Dubey
 */
import { act, render, screen } from '@testing-library/react';
import { Layout } from '@/layout/Layout';

it('leaves no role="alert" on the Next.js route announcer', async () => {
  render(
    <Layout>
      <p role="alert">Title is required</p>
    </Layout>,
  );
  // What Next.js 12 mounts (through a portal) after hydration.
  const host = document.createElement('next-route-announcer');
  host.innerHTML = '<p aria-live="assertive" id="__next-route-announcer__" role="alert"></p>';
  document.body.appendChild(host);
  await act(async () => {
    await Promise.resolve();
  });
  expect(screen.getAllByRole('alert')).toHaveLength(1);
  expect(screen.getByRole('alert')).toHaveTextContent('Title is required');
});
