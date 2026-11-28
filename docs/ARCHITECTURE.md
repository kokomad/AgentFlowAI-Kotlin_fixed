# Architecture and design notes

```mermaid
flowchart LR
  UI[Compose UI / ViewModel] --> DB[(Room task history)]
  UI --> Vault[Android Keystore AES-GCM]
  UI --> WV[HTTPS WebView · JS off]
  UI -->|Retrofit + bearer token| API[Express API]
  UI -->|WorkManager| Provider[Chat Completions / GPT Image API]
  API --> PG[(PostgreSQL)]
  API --> Redis[(Redis / BullMQ)]
  Redis --> Worker[Task Worker]
  Worker --> PG
  Worker -->|Read-only, HTTPS allowlist| PW[Playwright / Chromium]
  Provider --> Media[MediaStore / app-private image files]
```

## Boundaries
- **Presentation:** one native Activity with Home, Tasks, Browser, My Creations, AI Models, Tools Hub and Settings sections. Dark palette, high-contrast cyan accent, Arabic/English text input and system RTL direction.
- **Local data:** Room task table with remote IDs, status, plan and result URI. Provider and backend bearer credentials use AES-GCM with a non-exportable Android Keystore key; ciphertext only is stored in private preferences. Generated image files go to MediaStore on Android 10+.
- **Browser:** HTTPS only, JavaScript and local file/content access disabled. Navigation outside HTTPS is blocked.
- **Backend:** authenticated single-user REST API with PostgreSQL and Redis/BullMQ. Android uses a locally stored bearer token; deployments for multiple users need a real identity provider and per-user authorization.
- **Execution:** WorkManager calls the configured provider for task planning and image generation. The server worker plans general tasks and uses Playwright only to read public text from a registered HTTPS origin; JavaScript, downloads, cross-origin requests, internal IPs and form actions are blocked.

## Database schema
`backend/schema.sql` defines:
- `tasks`: id, user_id, name, prompt, status, progress, JSON plan/result, safe error message, timestamps.
- `tools`: id, user_id, name, type, HTTPS website URL, capability list and enabled state.
- `creations`: task relation, media kind/title/MIME type/storage URL and timestamp.

The app can also store one image result URI on a completed task. Image bytes are saved under `Pictures/AgentFlow AI` on Android 10+.

The Android app uses a separate local Room `tasks` table, including remote task IDs and result URIs; schema migrations are included.

## UI design system
Default canvas `#0A0F1C`, cards `#141D2F`, raised surfaces `#1B263B`, text `#EFF4FF`, muted `#99A9C2`, cyan action `#44DADD`, purple secondary `#8474FF`; rounded 18–22dp cards and large task composer. Dark mode is the only implemented theme in this phone-compatible edition.
