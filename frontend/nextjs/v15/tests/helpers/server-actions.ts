/**
 * What Next.js's client router does with a Server Action that calls
 * redirect(): the action throws NEXT_REDIRECT on the server, and the router
 * navigates to that URL instead of reporting an error. In jsdom there is no
 * router, so tests wrap actions with followRedirects() and read where the
 * app went from `navigations`.
 *
 * @author Animesh Kumar Dubey
 */
import { getURLFromRedirectError } from 'next/dist/client/components/redirect';
import { isRedirectError } from 'next/dist/client/components/redirect-error';

export const navigations: string[] = [];

export function followRedirects<Args extends unknown[], Result>(action: (...args: Args) => Promise<Result>) {
  return async (...args: Args): Promise<Result | undefined> => {
    try {
      return await action(...args);
    } catch (error) {
      if (!isRedirectError(error)) throw error;
      navigations.push(getURLFromRedirectError(error));
      // Like a navigation, the form keeps its previous state.
      return args[0] as Result | undefined;
    }
  };
}
