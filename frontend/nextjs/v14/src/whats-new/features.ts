/**
 * The headline Next.js 14.x features this page explains, with the release that
 * shipped them.
 *
 * @author Animesh Kumar Dubey
 */
export const FEATURES = {
  serverActions: {
    title: 'Server Actions are stable',
    release: '14.0',
    text: "An async function marked 'use server' can be a form's action: the form posts to it, it changes data on the server, and revalidatePath() refreshes what the page shows. This app signs you in and out with Server Actions.",
  },
  formHooks: {
    title: 'useFormState and useFormStatus',
    release: '14.0 (React canary hooks bundled by Next.js)',
    text: "useFormState turns an action's return value into component state (sign-in errors work this way); useFormStatus tells a button inside the form that the action is running. React 19 renames useFormState to useActionState (see the v15 tutorial).",
  },
  viewport: {
    title: 'Metadata: the viewport export',
    release: '14.0',
    text: 'viewport and themeColor moved out of `metadata` into their own `viewport` export (or generateViewport). The root layout exports a theme colour; read it back below.',
  },
  later: {
    title: 'Also in 14, not used here',
    release: '14.0 to 14.2',
    text: 'Partial Prerendering (a developer preview in 14.0: a static shell with dynamic holes, experimental.ppr on canary), faster local development with Turbopack (next dev --turbo, release candidate by 14.2), and Node.js 18.17 as the new minimum.',
  },
} as const;
