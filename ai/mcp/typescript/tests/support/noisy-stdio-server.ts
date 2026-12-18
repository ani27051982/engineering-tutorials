// Test support: a stdio server whose tool calls console.log, to prove serveStdio keeps stdout
// for the protocol only.
//
// Author: Animesh Kumar Dubey
import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { serveStdio } from '../../03-transports/stdio-server.js';

const server = new McpServer({ name: 'noisy', version: '1' });
server.registerTool('noisy', { description: 'Logs with console.log, then answers' }, async () => {
  console.log('debug output that must not reach stdout');
  return { content: [{ type: 'text', text: 'still fine' }] };
});
void serveStdio(server, 'noisy');
