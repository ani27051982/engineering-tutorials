/**
 * Statically generated page showing its generation time, rebuilt on demand by
 * the ISR demo.
 *
 * @author Animesh Kumar Dubey
 */
import type { GetStaticProps } from 'next';
import Head from 'next/head';

/** Props baked into the static HTML at build (or regeneration) time. */
export interface IsrPageProps {
  generatedAt: string;
}

/**
 * getStaticProps runs at build time, not per request. Without `revalidate`
 * the page would never change; /api/revalidate rebuilds it on demand.
 */
export const getStaticProps: GetStaticProps<IsrPageProps> = async () => ({
  props: { generatedAt: new Date().toISOString() },
});

/** /whats-new/isr: the page the on-demand ISR demo regenerates. */
export default function IsrPage({ generatedAt }: IsrPageProps) {
  return (
    <>
      <Head>
        <title>On-demand ISR</title>
      </Head>
      <h1>A statically generated page</h1>
      <p>
        Generated at <time data-testid="isr-generated-at">{generatedAt}</time>
      </p>
    </>
  );
}
