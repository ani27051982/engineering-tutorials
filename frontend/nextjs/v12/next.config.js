/**
 * Next.js 12 configuration.
 *
 * @type {import('next').NextConfig}
 *
 * @author Animesh Kumar Dubey
 */
module.exports = {
  reactStrictMode: true,
  // SWC minification instead of Terser: opt-in in 12.x, the default from 13.
  swcMinify: true,
  // The tutorial has no ESLint setup; `next build` would otherwise warn about it.
  eslint: { ignoreDuringBuilds: true },
  poweredByHeader: false,
};
