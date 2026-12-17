/**
 * jsdom, plus Node's own fetch/Request/Response/Headers.
 *
 * jest-environment-jsdom only exposes what jsdom implements, and jsdom has no
 * fetch API. Route handlers and NextResponse are built on those Web classes,
 * so a test that renders a form AND runs the real route handler in the same
 * process opts into this environment with a docblock:
 *   @jest-environment ./tests/helpers/jsdom-with-web-fetch.js
 *
 * @author Animesh Kumar Dubey
 */
const JsdomEnvironment = require('jest-environment-jsdom').default;

const WEB_GLOBALS = ['fetch', 'Request', 'Response', 'Headers', 'ReadableStream', 'TextEncoder', 'TextDecoder'];

class JsdomWithWebFetch extends JsdomEnvironment {
  async setup() {
    await super.setup();
    for (const name of WEB_GLOBALS) {
      if (this.global[name] === undefined) this.global[name] = globalThis[name];
    }
  }
}

module.exports = JsdomWithWebFetch;
