// STAND-INS for lesson 04: a deterministic "model" for sampling and a scripted "user" for
// elicitation. A real client would call its LLM provider (after showing the request to the user)
// and render a form; these exist so every demo and test runs offline with fixed answers.
//
// Author: Animesh Kumar Dubey
import type {
  CreateMessageRequest,
  CreateMessageResult,
  ElicitRequest,
  ElicitResult
} from '@modelcontextprotocol/sdk/types.js';

/** Mood keyword to preferred title. Not an LLM: a lookup table that always gives the same answer. */
const MOOD_TO_TITLE: Record<string, string> = {
  gothic: 'Dracula',
  spooky: 'Frankenstein',
  sea: 'Moby-Dick',
  romance: 'Pride and Prejudice',
  future: 'The Time Machine'
};

/** Stand-in for the client's model. Picks a book id from the list the server sent. */
export class FakeSamplingModel {
  readonly calls: CreateMessageRequest['params'][] = [];

  constructor(
    readonly modelName = 'fake-librarian-1',
    private readonly override?: string
  ) {}

  handle = async (params: CreateMessageRequest['params']): Promise<CreateMessageResult> => {
    this.calls.push(params);
    const last = params.messages.at(-1);
    const prompt = last && !Array.isArray(last.content) && last.content.type === 'text' ? last.content.text : '';
    const mood = /^Mood: (.*)$/m.exec(prompt)?.[1]?.toLowerCase() ?? '';
    const lines = prompt.split('\n').filter((l) => /^bk-\d{3}: /.test(l));
    const wanted = Object.entries(MOOD_TO_TITLE).find(([k]) => mood.includes(k))?.[1];
    const pick = lines.find((l) => wanted && l.includes(wanted)) ?? lines[0] ?? 'none';
    const text = this.override ?? pick.slice(0, 6);
    return { role: 'assistant', content: { type: 'text', text }, model: this.modelName, stopReason: 'endTurn' };
  };
}

/** Stand-in for the user answering forms. Plays back answers in order; records what it was asked. */
export class ScriptedUser {
  readonly asked: string[] = [];

  constructor(private readonly answers: ElicitResult[]) {}

  handle = async (params: ElicitRequest['params']): Promise<ElicitResult> => {
    this.asked.push(params.message);
    const next = this.answers.shift();
    if (!next) throw new Error('ScriptedUser ran out of answers');
    return next;
  };
}
