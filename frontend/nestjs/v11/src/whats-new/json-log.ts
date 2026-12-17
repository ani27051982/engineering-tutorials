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
 * It reuses the logger's own protected helpers rather than rebuilding the
 * line, so what it returns is byte for byte what went to stdout.
 */
export class CapturingJsonLogger extends ConsoleLogger {
  /** The last JSON line printed (without the newline). */
  lastLine: string | null = null;

  constructor(context: string) {
    super(context, { json: true, colors: false });
  }

  protected printAsJson(message: unknown, options: { context: string; logLevel: LogLevel; writeStreamType?: 'stdout' | 'stderr'; errorStack?: unknown }): void {
    this.lastLine = this.stringifyJsonLogObject(this.getJsonLogObject(message, options));
    super.printAsJson(message, options);
  }
}
