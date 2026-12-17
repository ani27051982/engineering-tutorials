/**
 * Next.js 13 configuration. The App Router (src/app) is stable since 13.4,
 * so no experimental flag is needed; swcMinify is now the default.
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
