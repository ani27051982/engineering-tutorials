/**
 * NestJS 10 entry point that creates the app, applies the shared settings,
 * enables shutdown hooks and listens on the configured port.
 *
 * @author Animesh Kumar Dubey
 */
import { Logger } from '@nestjs/common';
import { ConfigService } from '@nestjs/config';
import { NestFactory } from '@nestjs/core';
import { AppModule } from './app.module';
import { configureApp } from './common/configure-app';

/** Boots the API: build the module graph, apply the shared settings, listen. */
async function bootstrap(): Promise<void> {
  const app = configureApp(await NestFactory.create(AppModule));
  // Close the database and other resources cleanly on Ctrl+C / SIGTERM.
  app.enableShutdownHooks();
  const port = Number(app.get(ConfigService).get('PORT', 3000));
  await app.listen(port);
  new Logger('Bootstrap').log(`NestJS 10 API on http://localhost:${port}/api (GraphQL: /graphql)`);
}

void bootstrap();
