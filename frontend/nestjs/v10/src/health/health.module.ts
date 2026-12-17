/**
 * NestJS module that wires the public health check controller.
 *
 * @author Animesh Kumar Dubey
 */
import { Module } from '@nestjs/common';
import { HealthController } from './health.controller';

/** Wires the public health endpoint. */
@Module({ controllers: [HealthController] })
export class HealthModule {}
