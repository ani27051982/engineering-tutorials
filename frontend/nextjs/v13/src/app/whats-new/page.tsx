import type { Metadata } from 'next';
import { FRAMEWORK_TITLE } from '@/layout/site';
import { WhatsNew } from '@/whats-new/WhatsNew';

export const metadata: Metadata = { title: "What's new" };

/** Render per request, so the server time is fresh and the slow part really streams. */
export const dynamic = 'force-dynamic';

/** /whats-new. */
export default function WhatsNewPage() {
  return (
    <>
      <h1>What&apos;s new in {FRAMEWORK_TITLE}</h1>
      <WhatsNew />
    </>
  );
}
