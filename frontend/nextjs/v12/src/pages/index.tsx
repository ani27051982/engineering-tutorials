/**
 * Static home page listing each tutorial lesson with a link and a one-line
 * summary.
 *
 * @author Animesh Kumar Dubey
 */
import Head from 'next/head';
import Link from 'next/link';
import { FRAMEWORK_TITLE, LESSONS } from '@/layout/site';

/** Home: one line per lesson. No data fetching, so Next.js prerenders it as static HTML at build time. */
export default function HomePage() {
  return (
    <>
      <Head>
        <title>{`${FRAMEWORK_TITLE} tutorial`}</title>
      </Head>
      <h1>{FRAMEWORK_TITLE} tutorial</h1>
      <ul>
        {LESSONS.map((lesson) => (
          <li key={lesson.href}>
            <Link href={lesson.href}>
              <a>{lesson.title}</a>
            </Link>
            : {lesson.summary}
          </li>
        ))}
      </ul>
    </>
  );
}
