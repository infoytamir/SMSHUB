# SMS HUB (TelePulse Portal shell)

Reconstructed, buildable source for `SMS_HUB_v1.0.3.apk`
(`com.nmzone.smshub`). This is a **thin WebView portal shell** — the actual UI
and business logic live in a remote web app; the native layer only provides the
JS bridge, notifications, keep-alive service and a self-updater.

> Reconstructed by static analysis of the shipped APK (DEX disassembly, binary
> XML + `resources.arsc` decoding). Class/field names in the original were
> R8-obfuscated; here they use readable names. Behaviour was reproduced as
> closely as the bytecode allowed.

## Layout

```
SMSHub/
├── .github/workflows/android.yml  # CI: builds + uploads debug & release APKs
├── settings.gradle.kts            # rootProject "SMSHub", includes :app
├── build.gradle.kts               # AGP + Kotlin plugin versions
├── gradle.properties
├── gradle/wrapper/…               # Gradle 8.7 wrapper properties
└── app/
    ├── build.gradle.kts           # namespace com.telepulse.portal
    ├── proguard-rules.pro         # keeps the @JavascriptInterface bridge
    └── src/main/
        ├── AndroidManifest.xml
        ├── assets/{app_meta.json, bot_brand.json}
        ├── java/com/telepulse/portal/
        │   ├── PortalConfig.kt            # all constants (URL, channels, actions)
        │   ├── BotApi.kt                  # api.php JSON client (pairing + actions)
        │   ├── BotSession.kt              # pairing token storage
        │   ├── LoginActivity.kt           # 6-digit pairing screen
        │   ├── MainActivity.kt            # WebView host + overlays + theme + back
        │   ├── PortalBridge.kt            # window.TelePulseNative
        │   ├── Notifications.kt           # channels + notification builders
        │   ├── OtpCopyReceiver.kt         # "Copy OTP" broadcast receiver
        │   ├── PortalKeepAliveService.kt  # foreground dataSync service
        │   ├── UpdateManager.kt           # APK download worker
        │   └── ApkInstaller.kt            # FileProvider -> package installer
        └── res/…                          # layout, values, xml, icons
```

## Build requirements

- JDK 17
- Android SDK with **platform 34** and build-tools 34.x
- Gradle 8.7+ (wrapper pins **8.7**; AGP 8.5.2 requires ≥ 8.7)

The `gradle-wrapper.jar` is intentionally **not committed** (binary). Generate
it once with either:

```bash
gradle wrapper --gradle-version 8.7      # if Gradle is installed
```

…or simply open the project in Android Studio, which creates it automatically.

> The bundled GitHub Actions workflow does **not** need the wrapper jar: it
> installs Gradle itself (see *CI* below), so pushing the repo is enough to get
> an APK without any local toolchain.

### Command line

```bash
# Debug APK (self-signed, installs directly)
./gradlew :app:assembleDebug
#  -> app/build/outputs/apk/debug/app-debug.apk

# Release APK (needs a signing config; R8/minify enabled)
./gradlew :app:assembleRelease
```

### CI (no local toolchain needed)

`.github/workflows/android.yml` builds on every push:

- **`app-debug.apk`** — debug build, signed with the debug key, installs directly.
- **`app-release.apk`** — R8-minified release build, signed with a throwaway
  keystore generated in the run so the artifact is actually installable. **For
  public distribution, replace it with your own keystore via repository secrets.**

To build:

1. Push this folder to a GitHub repository (any branch triggers the run).
2. Open the repo's **Actions** tab and wait for the green run (~3–5 min).
3. Under the run, open **Artifacts** and download `app-debug` (or `app-release`),
   unzip it and install the APK.

## Signing

The original APK was built with **Signflinger** (i.e. a debug/self-signed
build). For a release build add a keystore and a `signingConfigs.release` block
to `app/build.gradle.kts`, or use Android Studio's *Generate Signed APK*.

## Connecting the app to your own bot

The app is a WebView shell, so it needs two things from your side: a **reachable
HTTPS mini-app** and a **way to identify the user**. The original backend
(`https://app.bot.ajkslrdjla.fyi`) is dead, so this section is the part that makes
the app actually work.

### The problem: no Telegram `initData`

The mini-app frontend expects `window.Telegram.WebApp.initData`, which only
Telegram can produce. A normal Android app cannot forge it. Instead this project
uses a **pairing code**:

```
LoginActivity ──auth_start──▶ api.php ──▶ bridge ──▶ 6-digit code
      │                                                  │
      │  user taps "Open Telegram"                       │
      ▼                                                  ▼
t.me/<bot>?start=login_CODE   or   /login CODE   ──▶  code bound to chat_id
      │
      │  LoginActivity polls auth_poll every 2.5 s
      ▼
auth_poll ──▶ status:"ready" + 40-hex token ──▶ BotSession (SharedPreferences)
      │
      ▼
MainActivity ──▶ WebView ──▶ window.TelePulseNative.apiCallAsync(id, action, json)
```

The token is long-lived (one year) and is only minted **after** the user proves
ownership of the Telegram account by sending the code from that chat.

### 1. Configure the phone-side constants

`app/src/main/java/com/telepulse/portal/PortalConfig.kt`:

| Constant | Set it to |
|---|---|
| `PORTAL_URL` | your mini-app HTTPS origin, e.g. `https://dracosms.com` (no trailing slash, no `/api.php`) |
| `API_PATH` | `"/api.php"` (already set) |
| `LOGIN_COMMAND` | `"login"` (already set; must match the bot command) |

`app/src/main/assets/bot_brand.json` — optional branding (`botId`, `botName`).
The shipped APK did not include this file, so the bridge returned empty strings.

### 2. Fix TLS on the host (blocking)

The WebView is a standard Android client: a certificate it cannot verify means a
blank screen with `net::ERR_CERT_AUTHORITY_INVALID`. **Do not add certificate
pinning or a "proceed anyway" handler** — fix the certificate instead.

On cPanel: **SSL/TLS Status → Run AutoSSL** (or Let's Encrypt) for the
`miniapp.` subdomain, then verify from any machine:

```bash
curl -sS "https://dracosms.com/api.php?health=1"
# {"ok":true,"php":"8.x","configured":true}
```

If `curl` needs `-k`, the chain is still broken and the app will fail too.

### 3. Backend requirements

Upload / keep in sync (paths relative to your bot folder):

| File | Purpose |
|---|---|
| `bot.py` | `/login <code>` command and `?start=login_CODE` deep link |
| `otp_miniapp.py` | bridge: pairing endpoints (`auth_start`, `auth_poll`), session tokens |
| `miniapp/public/api.php` | Web entry point; forwards app tokens to the bridge |
| `miniapp/public/js/app.js` | UI; calls `window.TelePulseNative.apiCallAsync` when in the APK |
| `miniapp/public/js/leaderboard.js` | leaderboard page; same native passthrough |
| `.env` | `MINIAPP_URL`, `MINIAPP_SECRET`, `MINIAPP_TOKEN_TTL`, `BOT_OWNER_ID` |
| `miniapp/config.php` | `bridge_url`, `bot_token`, `miniapp_secret`, `token_ttl` |

> **Update the bridge before the app.** `auth_poll` now needs the `key` returned
> by `auth_start`; an older bridge ignores it (fine) but a newer bridge rejects a
> poll without it. Deploy the backend first, then install the new APK.

Restart the bot and confirm the bridge started:

```
🕸 Mini app bridge listening on 0.0.0.0:20003
```

**`miniapp/config.php` must stay out of the web root** (or at least out of
`public_html`). It holds the bot token and the mini-app HMAC secret in plain
text. If it was ever exposed, rotate **both**:

- Telegram bot token: @BotFather → `/revoke`
- `miniapp_secret`: any long random string, updated in `.env` **and**
  `config.php`

And keep `data/miniapp_logins.json` (the pairing/session store) outside the
web root too — it contains live bearer tokens.

### 4. Test the backend before touching the app

```bash
BASE=https://dracosms.com/api.php

# 1. ask for a code
curl -sS -X POST "$BASE" -H 'Content-Type: application/json' \
     -d '{"action":"auth_start"}'
# -> {"ok":true,"code":"123456","key":"<40 hex>","bot":"your_bot","expires_in":1800}

# 2. send "/login 123456" to the bot in Telegram

# 3. poll until ready (repeat until status != "pending")
#    `key` from step 1 is required: without it the bridge always answers
#    "expired", so 6-digit codes cannot be guessed or enumerated.
curl -sS -X POST "$BASE" -H 'Content-Type: application/json' \
     -d '{"action":"auth_poll","code":"123456","key":"<40 hex>"}'
# -> {"ok":true,"status":"ready","token":"<40 hex>"}

# 4. use the token
curl -sS -X POST "$BASE" -H 'Content-Type: application/json' \
     -d '{"action":"me","token":"<40 hex>"}'
# -> {"ok":true,"user":{...},"config":{...}}
```

All four steps must pass. If step 1 returns
`Bot bridge unreachable`, `bridge_url` in `config.php` is wrong or the bridge is
not running. If step 3 stays `pending`, the `/login` handler did not run — check
the bot log. If step 3 says `expired` although you just sent `/login`, the `key`
was omitted or does not match the one from step 1.

`auth_start` / `auth_poll` are rate-limited to 12 requests per minute per IP.

### 5. Build and install the APK

See *CI* above, then install `app-debug.apk`. On first launch the app shows the
6-digit code; after `/login` the mini-app opens with your real data.

## Configuration you will likely want to change

| Where | What | Note |
|---|---|---|
| `PortalConfig.PORTAL_URL` | your mini-app origin | See *Connecting the app to your own bot*. |
| `app/src/main/assets/bot_brand.json` | `botId`, `botName` | The shipped APK did **not** include this file, so the bridge returned empty strings. Fill it in to brand the app. |
| `PortalConfig.VERSION_*` | `3` / `"1.0.3"` | Keep in sync with `build.gradle.kts`. |

## Native ⇄ web contract

`MainActivity` injects the bridge as `window.TelePulseNative` and calls two web
callbacks. The web app must implement them, otherwise it silently no-ops.

**JS → native** (`window.TelePulseNative.*`):

| Method | Purpose |
|---|---|
| `copyText(text)` | copy to clipboard (label `SMSHUB`) |
| `readClipboard()` → `String` | read clipboard (marshalled to the main looper, awaited ≤1500 ms) |
| `getBotId()` / `getBotName()` → `String` | branding |
| `getHandshakeToken()` → `String` | `"TelePulseAndroid/1"` |
| `getVersionCode()` → `int` | `3` |
| `getVersionName()` → `String` | `"1.0.3"` |
| `isIgnoringBatteryOptimizations()` → `boolean` | |
| `requestIgnoreBatteryOptimizations()` → `boolean` | opens settings |
| `saveBase64File(name, mime, base64)` → `boolean` | writes to Downloads |
| `setTheme(theme)` | `"light"` / `"dark"` |
| `setSessionActive(active, botName)` | starts/stops keep-alive |
| `showOtpNotification(service, phone, code)` | heads-up + Copy action |
| `vibrate(ms)` | 10..250 ms |
| `downloadAndInstallUpdate(url, bearer, versionName)` | self-updater; returns `Boolean` |
| `isSignedIn()` → `boolean` | true when a pairing token is stored |
| `signOut()` | clears the pairing token |
| `apiCallAsync(requestId, action, payloadJson)` | **async**; performs one `api.php` action with the pairing token and answers through `window.__onApiResult(requestId, json)` |

**Native → JS** (`evaluateJavascript`):

- `window.__onNativeResume(source)` — on `onResume` (`"resume"`), `onNewIntent`
  (`"intent"`) and network available (`"network"`)
- `window.__onAppUpdateProgress(percent, status, message)` — updater progress
  (**percentage first**, exactly as the original emits it)
- `window.__onApiResult(requestId, json)` — result of a pending
  `apiCallAsync` call

### OTP notification format

Recovered from the original `NotificationCompat.Builder` construction (not a
`BigTextStyle`):

- title: `"<service> OTP: <code>"`, or `"SMS HUB OTP: <code>"` when no service
- text: `"<phone> · Code: <code>"`, or `"OTP Code: <code>"` when no phone
- action: `"Copy <code>"` → `OtpCopyReceiver` (clipboard label `SMSHUB_OTP`)
- flags: raw `Notification.flags |= 0x0A`
  (`FLAG_ONGOING_EVENT` \| `FLAG_ONLY_ALERT_ONCE`)
- channel: `smshub_otp_alerts` (HIGH), category `msg`, small icon `ic_launcher_dark`
- id: `code.hashCode() + 32767 + 500 + 2000`

The keep-alive service notification uses channel `smshub_live_service` (LOW),
id `1001`, title `"SMS HUB · <botName>"` / `"SMS HUB · Live OTP Active"`.

Update-progress status values emitted to the web app: `permission_required`,
`downloading`, `ready`, `installing`, `error`.

Request headers sent on the portal load and on update downloads:
`X-TelePulse-App`, `X-App-Version-Code`, `X-App-Version-Name`.

## Security notes

This app intentionally reproduces the original's capabilities. Before shipping
publicly, reconsider:

- `REQUEST_INSTALL_PACKAGES` + the self-updater (arbitrary APK install) is a
  large attack surface and blocks Play Store distribution.
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, clipboard read, and the foreground
  `dataSync` service are also flagged by Play policy.
- `network_security_config.xml` keeps `cleartextTrafficPermitted="false"`; keep
  it that way.

## Not verified here

The project was reconstructed from a decompiled APK and **was not compiled** in
this environment (no JDK/SDK available). Build it in Android Studio or CI and
report any compile errors.
