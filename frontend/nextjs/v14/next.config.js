/**
 * Next.js 14 configuration. Server Actions are stable: the
 * experimental.serverActions flag of 13.4/13.5 is gone.
 *
 * @type {import('next').NextConfig}
 *
 * @author Animesh Kumar Dubey
 */
module.exports = {
  reactStrictMode: true,
  // The tutorial has no ESLint setup; `next build` would otherwise warn about it.
  eslint: { ignoreDuringBuilds: true },
  poweredByHeader: false,
};
