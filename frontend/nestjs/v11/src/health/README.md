# health/

`GET /api/health` → `{ "status": "ok" }`, public. The smallest possible
controller, and the URL a load balancer, `docker HEALTHCHECK` or the curl
check in the README polls. A production app adds readiness checks (database,
downstream services) with `@nestjs/terminus`.
