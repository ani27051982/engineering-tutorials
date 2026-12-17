import Head from 'next/head';
import { FRAMEWORK_TITLE } from '@/layout/site';
import { WhatsNew } from '@/whats-new/WhatsNew';

/** /whats-new. */
export default function WhatsNewPage() {
  return (
    <>
      <Head>
        <title>{`What's new in ${FRAMEWORK_TITLE}`}</title>
      </Head>
      <h1>What&apos;s new in {FRAMEWORK_TITLE}</h1>
      <WhatsNew />
    </>
  );
}
