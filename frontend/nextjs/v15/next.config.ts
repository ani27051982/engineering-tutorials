/**
 * TypeScript Next.js 15 configuration enabling strict mode, ignoring ESLint
 * during builds and removing the powered-by header.
 *
 * @author Animesh Kumar Dubey
 */
import type { NextConfig } from 'next';

/**
 * Next.js 15 configuration. New in 15: the config file itself can be
 * TypeScript (next.config.ts), typed with NextConfig.
 */
const nextConfig: NextConfig = {
  reactStrictMode: true,
  // The tutorial has no ESLint setup; `next build` would otherwise warn about it.
  eslint: { ignoreDuringBuilds: true },
  poweredByHeader: false,
};

export default nextConfig;
