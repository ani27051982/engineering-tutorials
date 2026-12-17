/**
 * NestJS todos module registering the todo entity, controller and service for
 * per-user CRUD.
 *
 * @author Animesh Kumar Dubey
 */
import { Module } from '@nestjs/common';
import { TypeOrmModule } from '@nestjs/typeorm';
import { TodoEntity } from './todo.entity';
import { TodosController } from './todos.controller';
import { TodosService } from './todos.service';

/** The todos lesson: per-user CRUD over the `todo` table. */
@Module({
  imports: [TypeOrmModule.forFeature([TodoEntity])],
  controllers: [TodosController],
  providers: [TodosService],
})
export class TodosModule {}
