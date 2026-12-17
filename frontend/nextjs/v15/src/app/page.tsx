import Link from 'next/link';
import { FRAMEWORK_TITLE, LESSONS } from '@/layout/site';

/** Home: a Server Component with no data, prerendered at build time. */
export default function HomePage() {
  return (
    <>
      <h1>{FRAMEWORK_TITLE} tutorial</h1>
      <ul>
        {LESSONS.map((lesson) => (
          <li key={lesson.href}>
            <Link href={lesson.href}>{lesson.title}</Link>: {lesson.summary}
          </li>
        ))}
      </ul>
    </>
  );
}
