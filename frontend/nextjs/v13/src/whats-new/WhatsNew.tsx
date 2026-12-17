/**
 * Body of the what's-new page rendering a section per Next.js 13 feature,
 * including a streamed Suspense demo and live demos.
 *
 * @author Animesh Kumar Dubey
 */
import Link from 'next/link';
import { Suspense, type ReactNode } from 'react';
import { Counter } from './Counter';
import { FEATURES } from './features';
import { ImageDemo } from './ImageDemo';
import { MetadataDemo } from './MetadataDemo';
import { RefreshButton } from './RefreshButton';
import { RouteHandlerDemo } from './RouteHandlerDemo';
import { ServerTime } from './ServerTime';
import { SlowServerData } from './SlowServerData';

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

/**
 * The body of /whats-new, a Server Component tree with Client Components
 * where interaction is needed. The first demo renders without waiting, so
 * the page is useful before the streamed part arrives.
 */
export function WhatsNew({ slowDelayMs = 800 }: { slowDelayMs?: number }) {
  return (
    <>
      <Section feature={FEATURES.appRouter}>
        <div data-testid="whatsnew-demo" className="card">
          <ServerTime />
          <Counter /> <RefreshButton />
        </div>
      </Section>
      <Section feature={FEATURES.streaming}>
        <div data-testid="whatsnew-demo" className="card">
          <Suspense fallback={<p data-testid="stream-fallback">Waiting for slow server data…</p>}>
            <SlowServerData delayMs={slowDelayMs} />
          </Suspense>
        </div>
      </Section>
      <Section feature={FEATURES.routeHandlers}>
        <RouteHandlerDemo />
      </Section>
      <Section feature={FEATURES.image}>
        <ImageDemo />
      </Section>
      <Section feature={FEATURES.link}>
        <div data-testid="whatsnew-demo" className="card">
          <Link href="/todos" className="button-link">
            Open the todos (a Link with no child a)
          </Link>
        </div>
      </Section>
      <Section feature={FEATURES.metadata}>
        <MetadataDemo />
      </Section>
      <Section feature={FEATURES.later} />
    </>
  );
}
