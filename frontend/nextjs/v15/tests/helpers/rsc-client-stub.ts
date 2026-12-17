/**
 * Stands in for `react-server-dom-webpack/client` in Jest. The App Router's
 * <Form> imports the router internals, which import the RSC client; that
 * client only runs inside a webpack bundle. Tests never fetch an RSC
 * payload (the mock router's push() just records the URL), so these throw.
 *
 * @author Animesh Kumar Dubey
 */
function notInTests(): never {
  throw new Error('RSC payloads are not fetched in unit tests');
}

export const createFromFetch = notInTests;
export const createFromReadableStream = notInTests;
export const encodeReply = notInTests;
export const createTemporaryReferenceSet = notInTests;
