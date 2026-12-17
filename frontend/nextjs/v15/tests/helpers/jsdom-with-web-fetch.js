/**
 * jsdom, plus Node's own fetch/Request/Response/Headers.
 *
 * jest-environment-jsdom only exposes what jsdom implements: no fetch API and
 * no TextEncoder. Route handlers, NextResponse and the App Router internals
 * behind next/link and next/form use those Web classes, so jest.config.js
 * makes this the default environment for v15.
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
