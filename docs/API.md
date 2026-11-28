# REST API
All routes use `Authorization: Bearer <API_BEARER_TOKEN>`. The backend is intentionally single-user; it ignores client-supplied identity headers and uses its configured `SINGLE_USER_ID`. JSON errors use `{ "error": "…" }`.

- `GET /api/health` — checks PostgreSQL and Redis.
- `POST /api/tasks` body `{ "prompt": "…" }` — returns 202 with task id/status/plan and enqueues work.
- `GET /api/tasks` — current caller's recent tasks.
- `GET /api/tasks/{id}` — task state, plan, result, error message.
- `POST /api/tasks/{id}/cancel` — attempts to remove queued work and mark cancelled.
- `POST /api/tasks/{id}/retry` — requeues failed/cancelled task.
- `GET /api/tools` — list this single-user deployment's tools as `{ "tools": [...] }`.
- `POST /api/tools` body `{ "name":"…", "type":"…", "websiteUrl":"https://…", "capabilities":[] }` — validates HTTPS and stores a tool for review.
- `PATCH /api/tools/{id}` body `{ "enabled": true|false }` — toggle a tool.
- `DELETE /api/tools/{id}` — remove a tool.
- `POST /api/tools/{id}/inspect` — enqueue a read-only inspection of the enabled site's public page, returning a task id.
- `GET /api/creations` — list stored result metadata as `{ "creations": [...] }`.

The API currently supports a private single-user deployment and is not an account/multi-tenant service. The browser inspector is read-only. Video generation, server-side downloads, workflow editing, and notification registration remain unavailable. Image generation is performed directly from Android using the locally configured provider key. Do not treat the bearer token as a multi-user authentication system.
