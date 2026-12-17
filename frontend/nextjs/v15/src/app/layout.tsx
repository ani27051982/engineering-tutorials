/**
 * Root App Router layout that defines title metadata and the separate viewport
 * theme colour export and wraps every page in the site shell.
 *
 * @author Animesh Kumar Dubey
 */
import type { Metadata, Viewport } from 'next';
import type { ReactNode } from 'react';
import { FRAMEWORK_TITLE } from '@/layout/site';
import { SiteShell } from '@/layout/SiteShell';
import '@/styles/globals.css';

/**
 * The Metadata API: titles and meta tags are exported data, not <Head>
 * elements. `template` fills in each page's own title.
 */
export const metadata: Metadata = {
  title: { default: `${FRAMEWORK_TITLE} tutorial`, template: `%s · ${FRAMEWORK_TITLE} tutorial` },
  description: 'The same five screens in every framework version, built the Next.js 15 way.',
};

/** Since 14.0, viewport settings and the theme colour have their own export. */
export const viewport: Viewport = { themeColor: '#111827' };

/**
 * The root layout replaces pages/_app.tsx and pages/_document.tsx: it owns
 * <html> and <body> and wraps every page. It stays mounted across
 * navigations, so the nav keeps its state.
 */
export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="en">
      <body>
        <SiteShell>{children}</SiteShell>
      </body>
    </html>
  );
}
