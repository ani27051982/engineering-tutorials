/**
 * Custom Document that renders the server-only HTML shell with the lang
 * attribute set to English.
 *
 * @author Animesh Kumar Dubey
 */
import { Head, Html, Main, NextScript } from 'next/document';

/** The HTML shell, rendered only on the server. Here just to set lang="en". */
export default function Document() {
  return (
    <Html lang="en">
      <Head />
      <body>
        <Main />
        <NextScript />
      </body>
    </Html>
  );
}
