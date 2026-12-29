/**
 * Applies the shared app settings, the API prefix, a global validation pipe and
 * CORS, used by main and the e2e tests.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication, ValidationPipe } from '@nestjs/common';

/** Every REST route lives under /api; GraphQL keeps its own /graphql path. */
export const API_PREFIX = 'api';

/**
 * Applies the app-wide settings that are *not* part of a module: the global
 * prefix, the validation pipe and CORS.
 *
 * main.ts and the e2e tests both call this, so the tests run the exact same
 * HTTP stack as production. (A classic mistake is to set the prefix or the
 * pipe only in main.ts and then wonder why the e2e tests disagree.)
 */
export function configureApp(app: INestApplication): INestApplication {
  app.setGlobalPrefix(API_PREFIX);
  app.useGlobalPipes(
    new ValidationPipe({
      // Drop properties that no DTO declares, so a client cannot sneak extra
      // columns (an `owner`, say) into an entity.
      whitelist: true,
      // Turn plain JSON into DTO instances, and a single `@Param('id') id: number` into a number.
      // A DTO field keeps its type (`?n=5` stays "5") unless it has @Type(() => Number).
      transform: true,
      // One message per field: the first rule that fails wins, as in validateLogin.
      stopAtFirstError: true,
    }),
  );
  // The frontend lessons run on other ports (4200, 3000, 4400...), so allow
  // cross-origin calls. A real deployment lists the allowed origins.
  app.enableCors();
  return app;
}
