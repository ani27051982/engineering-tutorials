/**
 * Public decorator and metadata key that let a route, controller or resolver
 * skip the global JWT guard.
 *
 * @author Animesh Kumar Dubey
 */
import { SetMetadata } from '@nestjs/common';

/** Metadata key the JwtAuthGuard looks for. */
export const IS_PUBLIC_KEY = 'isPublic';

/**
 * Marks a controller, route or resolver as open to anonymous callers.
 *
 * The guard is global, so every route is protected unless it says otherwise:
 * forgetting the decorator fails *closed* (401), never open.
 */
export const Public = () => SetMetadata(IS_PUBLIC_KEY, true);
