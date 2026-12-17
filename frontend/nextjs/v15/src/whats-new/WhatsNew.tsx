/**
 * Body of the what's-new page rendering Next.js 15 feature sections with the
 * shout, greeting, time, after and instrumentation demos.
 *
 * @author Animesh Kumar Dubey
 */
import type { ReactNode } from 'react';
import { AfterDemo } from './AfterDemo';
import { shout } from './actions';
import { FEATURES } from './features';
import { GreetingDemo } from './GreetingDemo';
import { InstrumentationDemo } from './InstrumentationDemo';
import { ShoutForm } from './ShoutForm';
import { TimeDemo } from './TimeDemo';

type Feature = { title: string; release: string; text: string };

function Section({ feature, children }: { feature: Feature; children?: ReactNode }) {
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

/** Props: the `name` search param for the greeting demo. */
export interface WhatsNewProps {
  name?: string;
}

/** The body of /whats-new: one section per feature, each with its demo. */
export function WhatsNew({ name }: WhatsNewProps) {
  return (
    <>
      <Section feature={FEATURES.react19}>
        <ShoutForm action={shout} />
      </Section>
      <Section feature={FEATURES.asyncApis}>
        <GreetingDemo name={name} />
      </Section>
      <Section feature={FEATURES.caching}>
        <TimeDemo />
      </Section>
      <Section feature={FEATURES.after}>
        <AfterDemo />
      </Section>
      <Section feature={FEATURES.instrumentation}>
        <InstrumentationDemo />
      </Section>
      <Section feature={FEATURES.later} />
    </>
  );
}
