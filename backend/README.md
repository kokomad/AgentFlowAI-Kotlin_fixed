# AgentFlow backend

This starter is a **single-user self-hosted service**. It provides authenticated task/tool APIs, PostgreSQL persistence, a Redis/BullMQ queue, and a Playwright worker that can inspect a user-added public HTTPS page in read-only mode.

## Run with Docker Compose

1. Copy `.env.example` to `.env` and replace both values with separate values from `openssl rand -hex 32`.
2. Run `docker compose up --build -d` from this directory.
3. Check `http://127.0.0.1:8080/api/health` from the host. The API binds to loopback only.
4. To connect an Android device over the internet, put the API behind a TLS reverse proxy and enter its public HTTPS base URL and `API_BEARER_TOKEN` in **Settings → Self-hosted backend**.

The API token is a bearer secret. It is encrypted in Android Keystore on the device, but an owner of the device can ultimately use their own token. Do not reuse it across tenants. Do not expose the API directly to the public internet without a TLS proxy, firewall, and request limits. Configure `SINGLE_USER_ID` if needed for this private service. Use separate random hex values for database password and API token.

## Local development

Requires Node 22+, PostgreSQL and Redis. From this folder run `npm ci`, apply `schema.sql`, set `DATABASE_URL`, `REDIS_URL`, and `API_BEARER_TOKEN` (at least 32 characters), then run `npm run dev` and `npm run worker` in separate processes. For production, build with `npm run build`, then run `npm run start` and `npm run start:worker` separately.

## Browser automation boundaries

`POST /api/tools/{id}/inspect` only opens an enabled registered tool's HTTPS origin, blocks cross-origin requests, disables JavaScript and downloads, rejects credentials/non-standard ports/private or reserved IPs, and extracts visible page text. It does not sign in, submit forms, click controls, bypass CAPTCHA, pay, or access local files. Some script-rendered pages will not yield content while JavaScript is disabled. Deploy the worker with restricted outbound network access as another layer of SSRF protection.

## API reference

See `../docs/API.md`. The general task worker currently returns a planning result; it does not call a model or generate media. A model API key configured in Android is never sent to this backend.
