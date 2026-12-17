/**
 * NestJS 11 entry point that creates the app with an optional JSON console
 * logger, applies shared settings and listens.
 *
 * @author Animesh Kumar Dubey
 */
import { ConsoleLogger, Logger } from '@nestjs/common';
import { ConfigService } from '@nestjs/config';
import { NestFactory } from '@nestjs/core';
import { AppModule } from './app.module';
import { configureApp } from './common/configure-app';

/**
 * Boots the API: build the module graph, apply the shared settings, listen.
 *
 * `LOG_FORMAT=json` switches Nest's own ConsoleLogger to one JSON object per
 * line (new in Nest 11), which log shippers such as Loki or CloudWatch parse
 * without a custom formatter. It is read from process.env because the logger
 * exists before ConfigService does.
 */
async function bootstrap(): Promise<void> {
  const json = process.env.LOG_FORMAT === 'json';
  const app = configureApp(
    await NestFactory.create(AppModule, { logger: new ConsoleLogger({ json, colors: !json }) }),
  );
  // Close the database and other resources cleanly on Ctrl+C / SIGTERM.
  app.enableShutdownHooks();
  const port = Number(app.get(ConfigService).get('PORT', 3000));
  await app.listen(port);
  // Logger (static) writes through the logger the app was created with.
  new Logger('Bootstrap').log(`NestJS 11 API on http://localhost:${port}/api (GraphQL: /graphql)`);
}

void bootstrap();
