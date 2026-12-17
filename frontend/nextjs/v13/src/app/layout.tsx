/**
 * Root App Router layout that defines the title template and description
 * metadata and wraps every page in the site shell.
 *
 * @author Animesh Kumar Dubey
 */
import type { Metadata } from 'next';
import type { ReactNode } from 'react';
import { FRAMEWORK_TITLE } from '@/layout/site';
import { SiteShell } from '@/layout/SiteShell';
import '@/styles/globals.css';

/**
 * The Metadata API (13.2): titles and meta tags are exported data, not
 * <Head> elements. `template` fills in each page's own title.
 */
export const metadata: Metadata = {
  title: { default: `${FRAMEWORK_TITLE} tutorial`, template: `%s · ${FRAMEWORK_TITLE} tutorial` },
  description: 'The same five screens in every framework version, built the Next.js 13 way.',
};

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
