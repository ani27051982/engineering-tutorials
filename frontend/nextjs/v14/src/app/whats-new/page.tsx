/**
 * Prerendered what's new route page that sets the title metadata and renders
 * the Next.js 14 feature demos.
 *
 * @author Animesh Kumar Dubey
 */
import type { Metadata } from 'next';
import { FRAMEWORK_TITLE } from '@/layout/site';
import { WhatsNew } from '@/whats-new/WhatsNew';

export const metadata: Metadata = { title: "What's new" };

/**
 * /whats-new. Prerendered at build time (it reads no cookies or headers);
 * the like button's revalidatePath('/whats-new') is what replaces that
 * cached render with one showing the new count.
 */
export default function WhatsNewPage() {
  return (
    <>
      <h1>What&apos;s new in {FRAMEWORK_TITLE}</h1>
      <WhatsNew />
    </>
  );
}
