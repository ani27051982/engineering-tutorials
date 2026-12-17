/**
 * Body of the what's-new page rendering Next.js 14 feature sections with the
 * like, shout and viewport demos.
 *
 * @author Animesh Kumar Dubey
 */
import type { ReactNode } from 'react';
import { shout } from './actions';
import { FEATURES } from './features';
import { LikeForm } from './LikeForm';
import { ShoutForm } from './ShoutForm';
import { ViewportDemo } from './ViewportDemo';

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

/** The body of /whats-new: a Server Component with Server Action forms. */
export function WhatsNew() {
  return (
    <>
      <Section feature={FEATURES.serverActions}>
        <LikeForm />
      </Section>
      <Section feature={FEATURES.formHooks}>
        <ShoutForm action={shout} />
      </Section>
      <Section feature={FEATURES.viewport}>
        <ViewportDemo />
      </Section>
      <Section feature={FEATURES.later} />
    </>
  );
}
