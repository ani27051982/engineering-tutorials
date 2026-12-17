/**
 * The headline Next.js 15.x features this page explains, with the release that
 * shipped them.
 *
 * @author Animesh Kumar Dubey
 */
export const FEATURES = {
  react19: {
    title: 'React 19 and useActionState',
    release: '15.0 (React 19 stable from 15.1)',
    text: "The App Router runs React 19. useActionState (from 'react') replaces useFormState: it returns the state, the form action and an isPending flag. Sign-in uses it, with the browser-side validation still running first.",
  },
  asyncApis: {
    title: 'Async request APIs and next/form',
    release: '15.0',
    text: 'cookies(), headers(), draftMode() and a page\'s params and searchParams are now Promises you await. The new <Form> from next/form submits a GET search as a client-side navigation; the catalogue filters use it too.',
  },
  caching: {
    title: 'Uncached by default',
    release: '15.0',
    text: 'fetch() requests, GET route handlers and the client router cache for pages are no longer cached by default. In 14 this route handler would have answered with its build time forever; now it runs per request. Opt in with cache: \'force-cache\', export const dynamic = \'force-static\' or revalidate.',
  },
  after: {
    title: 'after(): work after the response',
    release: '15.1 (experimental in 15.0)',
    text: 'after(callback) from next/server runs the callback once the response has been sent: logging and analytics stop delaying the user. This page logs each visit, and the sign-in action logs each sign-in, that way.',
  },
  instrumentation: {
    title: 'instrumentation.ts is stable',
    release: '15.0',
    text: 'register() runs once when the server starts (set up tracing here); the new onRequestError hook reports every server error with its route and request.',
  },
  later: {
    title: 'Also in 15, not demoed here',
    release: '15.0 to 15.5',
    text: 'Turbopack for next dev is stable (this project\'s npm start runs next dev --turbopack); next build --turbopack reached beta in 15.5. next.config.ts is supported (this project uses one). Node.js middleware is stable in 15.5, typed routes and the React Compiler are experimental, and Node.js 18.18 is the minimum.',
  },
} as const;
