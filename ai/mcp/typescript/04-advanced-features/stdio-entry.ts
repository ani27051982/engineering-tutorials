// Lesson 04 server over stdio (used by the integration tests to run sampling, elicitation,
// progress and cancellation across a real process boundary). Logs go to stderr.
//
// Author: Animesh Kumar Dubey
import { Catalogue } from '../shared/catalogue.js';
import { isMain } from '../shared/harness.js';
import { serveStdio } from '../03-transports/stdio-server.js';
import { createAdvancedLibraryServer } from './server.js';

if (isMain(import.meta.filename)) {
  const server = createAdvancedLibraryServer(new Catalogue(), {
    onCancelled: (tool, step) => console.error(`[advanced-stdio] ${tool} cancelled after ${step} books`)
  });
  void serveStdio(server, 'advanced-stdio');
}
