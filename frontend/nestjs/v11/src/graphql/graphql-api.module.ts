/**
 * NestJS GraphQL module serving a code-first Apollo schema at /graphql and
 * passing the Express request to the context.
 *
 * @author Animesh Kumar Dubey
 */
import { ApolloDriver, ApolloDriverConfig } from '@nestjs/apollo';
import { Module } from '@nestjs/common';
import { GraphQLModule } from '@nestjs/graphql';
import { Request } from 'express';
import { GraphQLFormattedError } from 'graphql';
import { CatalogModule } from '../catalog/catalog.module';
import { CatalogResolver } from './catalog.resolver';

/**
 * What REST does for an exception nobody expected: the client reads "Internal
 * server error", the log keeps the details (Nest writes them). Errors with a
 * code of their own, such as a bad `sort` or an unknown field, pass unchanged.
 */
export function hideUnexpectedError(error: GraphQLFormattedError): GraphQLFormattedError {
  if (error.extensions?.code !== 'INTERNAL_SERVER_ERROR') return error;
  return { message: 'Internal server error', path: error.path, extensions: { code: 'INTERNAL_SERVER_ERROR' } };
}

/**
 * The GraphQL lesson: Apollo Server behind `/graphql`, schema generated from
 * the decorated classes (code first).
 *
 * - `autoSchemaFile: true` keeps the generated SDL in memory; give it a path
 *   (`'schema.gql'`) to write it to disk for review.
 * - `context` passes the Express request on, so the global JwtAuthGuard can
 *   read the Authorization header for non-public resolvers.
 * - The path is `/graphql`, outside the REST `/api` prefix (GraphQLModule
 *   ignores the global prefix unless `useGlobalPrefix: true`).
 * - `includeStacktraceInErrorResponses: false` and `formatError` keep server
 *   internals out of the answers. By default Apollo Server adds the stack trace
 *   to every error unless NODE_ENV is "production" or "test".
 */
@Module({
  imports: [
    GraphQLModule.forRoot<ApolloDriverConfig>({
      driver: ApolloDriver,
      path: '/graphql',
      autoSchemaFile: true,
      sortSchema: true,
      playground: false,
      context: ({ req }: { req: Request }) => ({ req }),
      includeStacktraceInErrorResponses: false,
      formatError: hideUnexpectedError,
    }),
    CatalogModule,
  ],
  providers: [CatalogResolver],
})
export class GraphqlApiModule {}
