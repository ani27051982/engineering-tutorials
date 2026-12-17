/**
 * Custom Pages Router App that imports global CSS and wraps every page in the
 * site layout.
 *
 * @author Animesh Kumar Dubey
 */
import type { AppProps } from 'next/app';
import { Layout } from '@/layout/Layout';
import '@/styles/globals.css';

/**
 * The Pages Router's custom App: wraps every page, so the nav lives here.
 * Global CSS may only be imported in this file.
 */
export default function TutorialApp({ Component, pageProps }: AppProps) {
  return (
    <Layout>
      <Component {...pageProps} />
    </Layout>
  );
}
