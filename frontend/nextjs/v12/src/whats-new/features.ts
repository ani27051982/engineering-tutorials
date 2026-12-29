/**
 * The statically generated page the on-demand ISR demo regenerates.
 *
 * @author Animesh Kumar Dubey
 */
export const ISR_PATH = '/whats-new/isr';

/** The headline Next.js 12.x features this page explains, with the release that shipped them. */
export const FEATURES = {
  middleware: {
    title: 'Middleware',
    release: '12.0 (beta), stable in 12.2',
    text: 'Code that runs before a request is routed, in the Edge runtime. It can redirect, rewrite or add headers. This app uses it to keep signed-out visitors away from /dashboard and, below, to tag an API response.',
  },
  react18: {
    title: 'React 18 support',
    release: '12.0 (experimental); React 18 stable from 12.1',
    text: 'Next.js 12 runs React 18: automatic batching, transitions, useId and streaming server rendering (experimental in 12). Type below: the list update is a transition, so typing stays smooth.',
  },
  image: {
    title: 'next/future/image',
    release: '12.2 (experimental), stable in 12.3',
    text: 'A leaner image component: one <img> element, native lazy loading, required alt text. It becomes plain next/image in Next.js 13.',
  },
  isr: {
    title: 'On-demand ISR',
    release: '12.1 (beta), stable in 12.2',
    text: 'Statically generated pages can be rebuilt when your data changes, by calling res.revalidate(path) from an API route, instead of waiting for a timer.',
  },
  swc: {
    title: 'The SWC compiler',
    release: '12.0; minification with swcMinify is opt-in in 12, the default from 13',
    text: 'SWC, a compiler written in Rust, replaces Babel and can replace Terser: much faster builds and refreshes. Nothing to click: it compiled this page, the tests (through next/jest) and, with swcMinify, minified the bundle.',
  },
} as const;
