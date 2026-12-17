/**
 * Custom 404 page with a not-found heading and a link back to the home page.
 *
 * @author Animesh Kumar Dubey
 */
import Head from 'next/head';
import Link from 'next/link';

/** Custom 404 page, prerendered at build time. */
export default function NotFoundPage() {
  return (
    <>
      <Head>
        <title>Page not found</title>
      </Head>
      <h1>Page not found</h1>
      <p>
        <Link href="/">
          <a>Back to the home page</a>
        </Link>
      </p>
    </>
  );
}
