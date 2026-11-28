# AgentFlow AI
**From Idea to Execution** — Kotlin + Jetpack Compose Android project with a GitHub Actions APK build.

## Download the APK
Extract the ZIP and place its contents (`app/`, `backend/`, `.github/`, and Gradle files) at the root of a GitHub repository, then push. Open **Actions → Android APK → latest successful run → Artifacts → AgentFlowAI-debug-apk** to download the APK. The workflow compiles `assembleDebug`; GitHub does not publish it automatically as a release. To create a release build, configure signing secrets and add a separate release workflow; never commit a keystore or passwords.

## Build locally
Requires JDK 17 and Android SDK API 36. From this folder:

```sh
bash ./gradlew assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## Current implemented features
- Native dark Compose interface with Home, Tasks, Browser, AI Models, Tools Hub, My Creations, and Settings.
- MVVM ViewModel, Kotlin Coroutines/Flow, Room task persistence, DataStore preferences, and WorkManager-backed provider planning that can continue when the app is closed.
- Local Arabic/English intent matching and task planning.
- Optional OpenAI-compatible HTTPS chat-completions provider for task plans, plus GPT Image API for one-image generation. Configure endpoint, chat/image model, and API key in **AI Models**; the key is encrypted with Android Keystore protected key material. Image generation asks before sending and may be billable. Results save to `Pictures/AgentFlow AI` on Android 10+ and app-private Pictures on older versions. Never put API keys in GitHub source or logs.
- HTTPS-only internal WebView with JavaScript, local file access, and content access disabled.
- Backend in `backend/`: authenticated API calls from the Android app for remote task queues and tool registration, with PostgreSQL, Redis/BullMQ, and a Playwright worker for read-only inspection of user-added public HTTPS sites.

## Known boundaries
This is a runnable foundation, not a full production autonomous agent. It supports one generated image through GPT Image, but does not generate video, authenticate to arbitrary websites, click or submit page forms, send FCM notifications, or execute multi-step workflows. The general backend task worker creates a plan only. OpenAI-compatible chat APIs can improve plans; Gemini/Anthropic need separate adapters. Playwright inspection is read-only and limited to registered public HTTPS sites. It never bypasses logins, CAPTCHAs, paywalls, or site protections.

## Project map
```text
app/src/main/java/com/agentflow/ai/
  MainActivity.kt                 Compose UI and ViewModel
  data/                           Room database/repository and DataStore
  domain/                         Intent planner, backend API client, cancellable provider clients and image worker
  security/KeyVault.kt            Keystore-backed AES-GCM encrypted provider key
backend/                          Express API, PostgreSQL schema, BullMQ + Playwright worker and Docker Compose
.github/workflows/android.yml     GitHub Actions APK build
```

## Backend
See `backend/README.md` for local service setup. The API is a single-user service protected by a bearer token, not a multi-tenant account system. Put it behind HTTPS and network restrictions before connecting from a phone.
