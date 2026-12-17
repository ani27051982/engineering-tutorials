/**
 * Async what's new route page that awaits searchParams for the greeting name,
 * logs a visit with after() and renders the demos.
 *
 * @author Animesh Kumar Dubey
 */
import type { Metadata } from 'next';
import { after } from 'next/server';
import { FRAMEWORK_TITLE } from '@/layout/site';
import { WhatsNew } from '@/whats-new/WhatsNew';
import { recordEvent } from '@/whats-new/server-log';

export const metadata: Metadata = { title: "What's new" };

/** Props Next.js 15 passes to a page: searchParams is a Promise. */
export interface WhatsNewRouteProps {
  searchParams: Promise<Record<string, string | string[] | undefined>>;
}

/**
 * /whats-new. Awaiting searchParams makes the page dynamic (rendered per
 * request), which the after() and greeting demos need.
 */
export default async function WhatsNewRoute({ searchParams }: WhatsNewRouteProps) {
  const { name } = await searchParams;
  // Runs after this response has been sent; the next load shows it.
  after(() => recordEvent('visit'));
  return (
    <>
      <h1>What&apos;s new in {FRAMEWORK_TITLE}</h1>
      <WhatsNew name={Array.isArray(name) ? name[0] : name} />
    </>
  );
}
