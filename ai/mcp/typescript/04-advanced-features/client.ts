// Lesson 04: a client that can serve the server's requests (sampling, elicitation) and receive
// its notifications (logging). Capabilities are advertised only for handlers you actually supply.
//
// Author: Animesh Kumar Dubey
import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import {
  CreateMessageRequestSchema,
  ElicitRequestSchema,
  LoggingMessageNotificationSchema,
  type ClientCapabilities,
  type CreateMessageRequest,
  type CreateMessageResult,
  type ElicitRequest,
  type ElicitResult,
  type LoggingMessageNotification
} from '@modelcontextprotocol/sdk/types.js';
import { CLIENT_INFO } from '../shared/harness.js';

export interface AdvancedClientHandlers {
  sample?: (params: CreateMessageRequest['params']) => Promise<CreateMessageResult>;
  elicit?: (params: ElicitRequest['params']) => Promise<ElicitResult>;
  onLog?: (params: LoggingMessageNotification['params']) => void;
}

export function createAdvancedClient(handlers: AdvancedClientHandlers): Client {
  const capabilities: ClientCapabilities = {};
  if (handlers.sample) capabilities.sampling = {};
  // Declare form mode explicitly. `elicitation: {}` also means form (the SDK normalises it for
  // older clients), but URL mode is only on when declared as `url: {}`.
  if (handlers.elicit) capabilities.elicitation = { form: {} };

  const client = new Client(CLIENT_INFO, { capabilities });
  const { sample, elicit, onLog } = handlers;
  // In a real host: show the request to the user, let them edit or refuse, then call the model.
  if (sample) client.setRequestHandler(CreateMessageRequestSchema, (req) => sample(req.params));
  if (elicit) client.setRequestHandler(ElicitRequestSchema, (req) => elicit(req.params));
  if (onLog) client.setNotificationHandler(LoggingMessageNotificationSchema, (n) => onLog(n.params));
  return client;
}
