/**
 * Status line driven by Pages Router events that shows a loading message while
 * the next page's data is fetched.
 *
 * @author Animesh Kumar Dubey
 */
import { useEffect, useState } from 'react';
import { useRouter } from 'next/router';

/**
 * Shows a status line while the Pages Router fetches the next page's
 * getServerSideProps data. With getServerSideProps there is no loading state
 * on the page itself: the old page stays on screen until the data for the new
 * one has arrived, so the only place to show progress is around the page,
 * using the router's events.
 */
export function RouteProgress() {
  const router = useRouter();
  const [target, setTarget] = useState<string | null>(null);

  useEffect(() => {
    if (!router) return;
    const start = (url: string) => setTarget(url);
    const done = () => setTarget(null);
    router.events.on('routeChangeStart', start);
    router.events.on('routeChangeComplete', done);
    router.events.on('routeChangeError', done);
    return () => {
      router.events.off('routeChangeStart', start);
      router.events.off('routeChangeComplete', done);
      router.events.off('routeChangeError', done);
    };
  }, [router]);

  if (!target) return null;
  return (
    <p role="status" className="route-progress">
      {target.startsWith('/catalog') ? 'Loading products…' : 'Loading…'}
    </p>
  );
}
