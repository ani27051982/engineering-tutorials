// Lesson 06: a minimal agent loop over MCP, written by hand (no LLM framework).
//   1. discover tools from the MCP server (tools/list, following cursors)
//   2. give the model the task and the tool specs
//   3. while the model asks for a tool: check it, call it over MCP, feed the result back
//   4. stop on a final answer or when the step budget runs out
//
// Author: Animesh Kumar Dubey
import type { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { McpError, type CallToolResult, type Tool } from '@modelcontextprotocol/sdk/types.js';
import { classifyFailure } from '../02-client/library-client.js';
import type { ChatMessage, ChatModel, ToolSpec } from './fake-model.js';

export interface AgentStep {
  tool: string;
  arguments: Record<string, unknown>;
  isError: boolean;
  result: string;
}

export interface AgentRun {
  answer: string;
  stoppedBy: 'final' | 'max_steps';
  steps: AgentStep[];
  messages: ChatMessage[];
}

export interface AgentOptions {
  client: Client;
  model: ChatModel;
  task: string;
  maxSteps?: number;
  toolTimeoutMs?: number;
  /** Policy hook: return false to refuse a tool call (for example, destructive tools without a human). */
  allowTool?: (tool: Tool, args: Record<string, unknown>) => boolean;
}

/** All tools, following nextCursor (bounded, in case a server never ends the list). */
export async function discoverTools(client: Client, maxPages = 20): Promise<Tool[]> {
  const tools: Tool[] = [];
  let cursor: string | undefined;
  for (let page = 0; page < maxPages; page += 1) {
    const result = await client.listTools(cursor ? { cursor } : undefined);
    tools.push(...result.tools);
    cursor = result.nextCursor;
    if (!cursor) return tools;
  }
  throw new Error(`tools/list did not finish after ${maxPages} pages`);
}

export function toToolSpec(tool: Tool): ToolSpec {
  return { name: tool.name, description: tool.description ?? '', inputSchema: tool.inputSchema };
}

/** What the model reads back: structuredContent as JSON when present, else the text blocks. */
export function renderResult(result: CallToolResult): string {
  if (result.structuredContent && !result.isError) return JSON.stringify(result.structuredContent);
  return result.content.map((c) => (c.type === 'text' ? c.text : `[${c.type}]`)).join('\n');
}

export async function runAgent(options: AgentOptions): Promise<AgentRun> {
  const { client, model, task, maxSteps = 6, toolTimeoutMs = 10_000, allowTool = () => true } = options;
  const tools = await discoverTools(client);
  const byName = new Map(tools.map((t) => [t.name, t]));
  const specs = tools.map(toToolSpec);
  const messages: ChatMessage[] = [{ role: 'user', content: task }];
  const steps: AgentStep[] = [];

  for (let i = 0; i < maxSteps; i += 1) {
    const turn = await model.next(messages, specs);
    messages.push({ role: 'assistant', turn });
    if (turn.type === 'final') return { answer: turn.text, stoppedBy: 'final', steps, messages };

    const tool = byName.get(turn.name);
    let content: string;
    let isError = true;
    if (!tool) {
      // Models invent tools. Say so and let the model recover; never guess what it meant.
      content = `Unknown tool "${turn.name}". Available: ${[...byName.keys()].join(', ')}`;
    } else if (!allowTool(tool, turn.arguments)) {
      content = `Tool "${turn.name}" was refused by policy.`;
    } else {
      try {
        const result = (await client.callTool({ name: turn.name, arguments: turn.arguments }, undefined, {
          timeout: toolTimeoutMs
        })) as CallToolResult;
        content = renderResult(result);
        isError = result.isError ?? false;
      } catch (err) {
        // Protocol errors and timeouts go back to the model too; the loop decides, not an exception.
        content = err instanceof McpError ? `MCP error ${err.code}: ${err.message}` : String(err);
        // No answer is not a failure: the server may have reserved the book before the timeout.
        if (['timeout', 'transport'].includes(classifyFailure(err))) {
          content += ' The tool may still have run: check before you call it again.';
        }
      }
    }
    steps.push({ tool: turn.name, arguments: turn.arguments, isError, result: content });
    messages.push({ role: 'tool', toolCallId: turn.id, name: turn.name, content, isError });
  }
  return { answer: `Stopped after ${maxSteps} steps without a final answer.`, stoppedBy: 'max_steps', steps, messages };
}

/** One line per step plus the answer, for demos and golden files. */
export function describeRun(run: AgentRun): string[] {
  return [
    ...run.steps.map((s, i) => `  step ${i + 1}: ${s.tool}(${JSON.stringify(s.arguments)}) -> ${s.isError ? 'ERROR ' : ''}${s.result}`),
    `  answer (${run.stoppedBy}): ${run.answer}`
  ];
}
