/**
 * The headline Next.js 13.x features this page explains, with the release that
 * shipped them.
 *
 * @author Animesh Kumar Dubey
 */
export const FEATURES = {
  appRouter: {
    title: 'The App Router and React Server Components',
    release: '13.0 (beta), stable in 13.4',
    text: 'The app/ directory: nested layouts, and components that run only on the server by default. The time below was rendered on the server and its code never reached your browser; the counter next to it is a Client Component.',
  },
  streaming: {
    title: 'Streaming with Suspense and loading.tsx',
    release: '13.0',
    text: 'The server sends the page in pieces: what is ready goes first, slower parts stream in when their data arrives. loading.tsx is a Suspense boundary for a whole route segment (see /catalog).',
  },
  routeHandlers: {
    title: 'Route handlers',
    release: '13.2',
    text: 'app/**/route.ts takes a Web Request and returns a Response, replacing pages/api. In Next.js 13 a GET handler that reads nothing from the request is static: built once and cached. Compare the two times below.',
  },
  image: {
    title: 'The new next/image',
    release: '13.0',
    text: 'next/future/image became next/image: a single <img>, native lazy loading, required alt. The old component lives on as next/legacy/image.',
  },
  link: {
    title: 'next/link renders the <a>',
    release: '13.0',
    text: 'No more child <a> inside <Link>: props such as className go on <Link> itself.',
  },
  metadata: {
    title: 'The Metadata API',
    release: '13.2',
    text: 'Pages and layouts export a metadata object (or generateMetadata) instead of rendering <Head>. This page exports its title; read it back below.',
  },
  later: {
    title: 'Also in 13, not used here',
    release: '13.0 to 13.5',
    text: 'Turbopack (next dev --turbo: alpha in 13.0, beta in 13.4) and Server Actions (alpha in 13.4 behind an experimental flag; stable in 14, see the v14 tutorial).',
  },
} as const;
