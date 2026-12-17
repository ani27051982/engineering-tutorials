/**
 * ConsoleLogger subclass in NestJS 11 JSON mode that keeps the last printed
 * line for the logging demo endpoint.
 *
 * @author Animesh Kumar Dubey
 */
import { ConsoleLogger, LogLevel } from '@nestjs/common';

/** One line as `ConsoleLogger({ json: true })` writes it. */
export interface JsonLogLine {
  level: LogLevel;
  pid: number;
  timestamp: number;
  message: unknown;
  context?: string;
}

/**
 * A `ConsoleLogger` in Nest 11's JSON mode that also keeps a copy of the
 * last line it printed, so the demo endpoint can show what was written.
 *
 * It keeps the very object the logger built for the line, instead of building
 * a second one: two builds can land on different milliseconds, and then the
 * copy's timestamp would not match what went to stdout.
 */
export class CapturingJsonLogger extends ConsoleLogger {
  /** The last JSON line printed (without the newline). */
  lastLine: string | null = null;

  constructor(context: string) {
    super(context, { json: true, colors: false });
  }

  protected getJsonLogObject(message: unknown, options: Parameters<ConsoleLogger['getJsonLogObject']>[1]) {
    const logObject = super.getJsonLogObject(message, options);
    // printAsJson stringifies this same object right after this call.
    this.lastLine = this.stringifyJsonLogObject(logObject);
    return logObject;
  }
}
