// Lesson 01 demo: start the server in memory, list what it offers and use each feature once.
// Run: npx tsx 01-first-server/demo.ts
//
// Author: Animesh Kumar Dubey
import { Catalogue } from '../shared/catalogue.js';
import { isMain, linkInMemory, runAsMain } from '../shared/harness.js';
import { createLibraryServer } from './server.js';

export async function runDemo(): Promise<string[]> {
  const lines: string[] = [];
  const { client, close } = await linkInMemory(createLibraryServer(new Catalogue()));
  try {
    const { tools } = await client.listTools();
    lines.push(`tools: ${tools.map((t) => t.name).join(', ')}`);
    const { resources } = await client.listResources();
    lines.push(`resources: ${resources.map((r) => r.uri).join(', ')}`);
    const { resourceTemplates } = await client.listResourceTemplates();
    lines.push(`templates: ${resourceTemplates.map((t) => t.uriTemplate).join(', ')}`);
    const { prompts } = await client.listPrompts();
    lines.push(`prompts: ${prompts.map((p) => p.name).join(', ')}`);

    const search = await client.callTool({ name: 'search_books', arguments: { query: 'shelley' } });
    lines.push(`search_books(shelley) -> ${JSON.stringify(search.structuredContent)}`);

    const reserved = await client.callTool({ name: 'reserve_book', arguments: { id: 'bk-002' } });
    lines.push(`reserve_book(bk-002) -> ${JSON.stringify(reserved.structuredContent)}`);
    const again = await client.callTool({ name: 'reserve_book', arguments: { id: 'bk-002' } });
    lines.push(`reserve_book(bk-002) again -> isError=${again.isError} ${JSON.stringify(again.content)}`);

    const book = await client.readResource({ uri: 'catalogue://books/bk-002' });
    const first = book.contents[0];
    lines.push(`read catalogue://books/bk-002 -> ${first && 'text' in first ? first.text : '?'}`);

    const prompt = await client.getPrompt({ name: 'summarise_book', arguments: { id: 'bk-003' } });
    const last = prompt.messages.at(-1);
    lines.push(`summarise_book(bk-003) -> ${prompt.messages.length} messages, last: ${last?.content.type === 'text' ? last.content.text : '?'}`);

    const completion = await client.complete({
      ref: { type: 'ref/resource', uri: 'catalogue://books/{id}' },
      argument: { name: 'id', value: 'bk-00' }
    });
    lines.push(`complete {id} from "bk-00" -> ${completion.completion.values.join(', ')}`);
  } finally {
    await close();
  }
  return lines;
}

if (isMain(import.meta.filename)) runAsMain(runDemo);
