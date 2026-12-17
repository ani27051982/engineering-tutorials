/**
 * Body of the what's-new page rendering a section per Next.js 12 feature with
 * its live demo.
 *
 * @author Animesh Kumar Dubey
 */
import type { ReactNode } from 'react';
import { FEATURES } from './features';
import { FutureImageDemo } from './FutureImageDemo';
import { MiddlewareDemo } from './MiddlewareDemo';
import { OnDemandIsrDemo } from './OnDemandIsrDemo';
import { TransitionDemo } from './TransitionDemo';

function Feature({ feature, children }: { feature: { title: string; release: string; text: string }; children?: ReactNode }) {
  return (
    <section>
      <h2>{feature.title}</h2>
      <p>
        <em>Next.js {feature.release}.</em> {feature.text}
      </p>
      {children}
    </section>
  );
}

/** The body of /whats-new: one section per headline feature, most with a live demo. */
export function WhatsNew() {
  return (
    <>
      <Feature feature={FEATURES.middleware}>
        <MiddlewareDemo />
      </Feature>
      <Feature feature={FEATURES.react18}>
        <TransitionDemo />
      </Feature>
      <Feature feature={FEATURES.image}>
        <FutureImageDemo />
      </Feature>
      <Feature feature={FEATURES.isr}>
        <OnDemandIsrDemo />
      </Feature>
      <Feature feature={FEATURES.swc} />
    </>
  );
}
