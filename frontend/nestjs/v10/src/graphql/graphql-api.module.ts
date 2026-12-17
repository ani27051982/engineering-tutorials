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
import { CatalogModule } from '../catalog/catalog.module';
import { CatalogResolver } from './catalog.resolver';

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
    }),
    CatalogModule,
  ],
  providers: [CatalogResolver],
})
export class GraphqlApiModule {}
