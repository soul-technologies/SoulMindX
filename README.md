# SoulMindX

**SoulMindX** is a hardened, modular Android AI workspace and coding studio built with Kotlin, Jetpack Compose, and Material 3. It combines live multi-provider AI chat/coding with real **MCP**, **Telegram Bot Bridge**, **SSH/SFTP**, **Shizuku/Root/ADB**, and **Local GGUF** tooling inside the **Tools** hub.

## Core Features

- **Code & Chat Modes:** Switch between engineering-focused Code sessions and conversational Chat sessions with collapsible reasoning/thinking accordions and formatted code blocks.
- **Multi-Provider BYOK Streaming:** Real OkHttp SSE streaming and connection testing for Gemini, OpenAI-compatible APIs, Anthropic, and Local/Ollama endpoints. Configure your API key in **Settings → Providers**.
- **Workspace File Manager & Editor:** Browse project files, edit UTF-8 code with atomic temp-file writes, inspect diffs, and preview HTML/web files inside a sandboxed WebView.
- **Universal Memory & Chat Agents:** Store persistent cross-session memories and choose from built-in or custom agent personas.
- **12 Color Palettes & Adaptive UI:** Defaults to the `FOREST` emerald theme (`#3DDC84`) with Dark, Light, and System modes, bundled Space Grotesk / Inter / JetBrains Mono typography, and responsive `NavigationBar` / `NavigationRail` layout.

## Power Tools Hub (`Tools` tab)

- **MCP (Model Context Protocol):** Real JSON-RPC 2.0 Streamable HTTP / SSE client (`initialize`, `notifications/initialized`, `tools/list`, `tools/call`, `resources/list`). Tokens are encrypted in `KeyVault`, HTTPS is enforced outside loopback hosts, and discovered tools are summarized into chat/code system prompts.
- **Telegram Bot Bridge:** Real Telegram Bot API client (`getMe`, long-polling `getUpdates`, `sendChatAction`, chunked `sendMessage`). Forwards authorized messages (optional numeric Chat ID allowlist) to your active SoulMindX AI provider with live activity logging. Bot token is encrypted and never logged.
- **SSH & SFTP Client:** Powered by modern JSch (`com.github.mwiede:jsch`) supporting password and Ed25519/ECDSA/RSA private key auth (all stored encrypted in `KeyVault`), explicit **SHA-256 host key fingerprint pinning** (TOFU with warning on key change), SSH command execution, and an SFTP file browser with SAF upload and download straight into your active workspace.
- **Shizuku / Root / Wireless ADB:** Registers `ShizukuProvider` and an AIDL `ShizukuShellService` (`UserService`) for real privileged command execution without hidden-API reflection, plus Root (`su`) detection/execution, unprivileged App Shell inside your workspace, explicit confirmation dialogs for privileged commands, Android debugging status checks, and a Wireless ADB TCP reachability probe.
- **Local GGUF / llama.cpp Hub:** Pure-Kotlin binary GGUF v1/v2/v3 header parser via Android SAF (`OpenDocument`, zero broad storage permissions) reading architecture, quantization, tensor count, context length, device RAM fit, and computing SHA-256 digests. Generates tuned `llama-server` loopback commands and connects directly to `http://127.0.0.1:<port>/v1` as an active provider. *(Note: this build environment has no Android NDK/CMake, and runtime `.so` downloads are avoided for Play Policy compliance, so on-device GGUF inference runs through a local loopback `llama-server` / Ollama backend.)*
- **Automations & Saved Answers:** Manage scheduled prompt automations and bookmarked assistant replies.

## Key Security & Performance Safeguards

- **Zero UI-thread blocking:** Eager `StateFlow<AppSettings>` backed by DataStore.
- **Indexed Room schema:** Composite database indexes (`messages(sessionId, createdAt)`, `sessions(updatedAt)`) with `exportSchema = true`.
- **Shared HTTP pool & lazy DI:** Single shared `OkHttpClient` with explicit timeouts inside a lazy `AppContainer`.
- **Network & WebView hardening:** `usesCleartextTraffic="false"` with loopback-only cleartext rules (`localhost`, `127.0.0.1`, `10.0.2.2`), plus sandboxed HTML preview.
- **Encrypted key vault excluded from backups:** All provider keys, MCP tokens, Telegram bot token, and SSH passwords/keys live in `EncryptedSharedPreferences` (`soulmindx_key_vault.xml`), excluded from cloud backup/device transfer.
- **Minimal Play-policy-clean permissions:** `INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS` (SAF document pickers used instead of broad storage permissions).
