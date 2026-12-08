# SMS HUB (native)

Buildable Android source for the **SMS HUB** app (`com.nmzone.smshub`),
reconstructing the screens of `SMS_HUB_v1.0.3.apk` as a **fully native UI**.

The original `SMS_HUB_v1.0.3.apk` was a thin WebView shell that loaded a remote
portal (`https://app.bot.ajkslrdjla.fyi`). That domain is dead, so the shell has
been replaced by real Android screens. The app now talks **directly** to the
owner's mini-app JSON endpoint (`https://dracosms.com/api.php`):

| Screen | What it shows |
|---|---|
| **Get Number** | balance, service/country pickers, prefix, quantity, your active numbers + incoming OTPs |
| **History** | last 24 h of OTPs with filter + CSV export |
| **Payment** | earned / pending / paid totals, withdrawal history (All / Pending / Paid) |
| **Leaderboard** | podium, your standing, ranked list (Today / Weekly / All-Time) |
| **Settings** | account summary, theme, refresh, sign-out |

No WebView, no JS bridge: every action is a plain `POST api.php` call.

> Source was recovered by static analysis of the shipped APK plus the live
> `api.php`/`otp_miniapp.py` contract. Class names use readable names.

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
    ├── proguard-rules.pro         # keeps the manifest-reached components
    └── src/main/
        ├── AndroidManifest.xml
        ├── assets/{app_meta.json, bot_brand.json}
        ├── java/com/telepulse/portal/
        │   ├── PortalConfig.kt            # all constants (URL, channels, actions)
        │   ├── BotApi.kt                  # api.php JSON client (pairing + actions)
        │   ├── BotSession.kt              # pairing token storage
        │   ├── LoginActivity.kt           # 6-digit pairing screen
        │   ├── MainActivity.kt            # native host: bottom nav + data + actions
        │   ├── ShellHost.kt               # shell <-> screens interface
        │   ├── Models.kt                  # parsed view-models (User, Service, …)
        │   ├── Ui.kt                      # shared view/formatting helpers
        │   ├── FileExporter.kt            # Downloads writer (CSV export)
        │   ├── UpdateLauncher.kt          # APK downloader + installer
        │   ├── Notifications.kt           # channels + notification builders
        │   ├── OtpCopyReceiver.kt         # "Copy OTP" broadcast receiver
        │   ├── PortalKeepAliveService.kt  # foreground dataSync service
        │   └── screens/                   # GetNumber, History, Payment, Leaderboard, Settings
        └── res/
            ├── layout/                    # activity_main + fragment_* + item_*
            ├── drawable/                  # ic_* icons + bg_* shapes
            └── values/                    # colors, strings, themes
```

## Build requirements

- JDK 17
- Android SDK with **platform 34** and build-tools 34.x
- Gradle 8.7+ (AGP 8.5.2 requires ≥ 8.7)

The `gradle-wrapper.jar` is intentionally **not committed** (binary). Generate
it once with `gradle wrapper --gradle-version 8.7`, or just open the project in
Android Studio, which creates it automatically.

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

The original APK was built with **Signflinger** (a debug/self-signed build). For
a release build add a keystore and a `signingConfigs.release` block to
`app/build.gradle.kts`, or use Android Studio's *Generate Signed APK*.

## Connecting the app to your own bot

The app needs two things: a **reachable HTTPS endpoint** and a **way to identify
the user**. The original backend (`https://app.bot.ajkslrdjla.fyi`) is dead; this
project uses the owner's own panel (`https://dracosms.com`).

### Pairing (no Telegram `initData` needed)

Telegram's Mini App `initData` can only be produced by Telegram, not by a plain
Android app. Instead this project uses a **pairing code**:

```
LoginActivity ──auth_start──▶ api.php ──▶ bridge ──▶ 6-digit code + key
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
MainActivity ──▶ BotApi ──▶ POST api.php {"action":…,"token":"<40 hex>"}
```

The token is long-lived (one year) and is only minted **after** the user proves
ownership of the Telegram account by sending the code from that chat.

### 1. Configure the phone-side constants

`app/src/main/java/com/telepulse/portal/PortalConfig.kt`:

| Constant | Set it to |
|---|---|
| `PORTAL_URL` | your API origin, e.g. `https://dracosms.com` (no trailing slash, no `/api.php`) |
| `API_PATH` | `"/api.php"` (already set) |
| `LOGIN_COMMAND` | `"login"` (already set; must match the bot command) |

### 2. TLS

`dracosms.com` uses a Let's Encrypt wildcard certificate, so the default system
trust store verifies it. `network_security_config.xml` keeps
`cleartextTrafficPermitted="false"` with system anchors only — **do not** add
certificate pinning or a "proceed anyway" handler; fix the certificate instead.

Verify from any machine (no `-k`):

```bash
curl -sS "https://dracosms.com/api.php?health=1"
# {"ok":true,"php":"8.x","configured":true}
```

### 3. Backend requirements

Upload / keep in sync (paths relative to your bot folder):

| File | Purpose |
|---|---|
| `bot.py` | `/login <code>` command and `?start=login_CODE` deep link |
| `otp_miniapp.py` | bridge: pairing endpoints (`auth_start`, `auth_poll`), session tokens, all action handlers |
| `miniapp/public/api.php` | web entry point; forwards app tokens to the bridge |
| `.env` | `MINIAPP_URL`, `MINIAPP_SECRET`, `MINIAPP_TOKEN_TTL`, `BOT_OWNER_ID` |
| `miniapp/config.php` | `bridge_url`, `bot_token`, `miniapp_secret`, `token_ttl` |

> **Update the bridge before the app.** `auth_poll` needs the `key` returned by
> `auth_start`; an older bridge ignores it (fine) but a newer bridge rejects a
> poll without it. Deploy the backend first, then install the new APK.

Restart the bot and confirm the bridge started:

```
🕸 Mini app bridge listening on 0.0.0.0:20003
```

**`miniapp/config.php` must stay out of the web root.** It holds the bot token
and the mini-app HMAC secret in plain text. If it was ever exposed, rotate
**both**:

- Telegram bot token: @BotFather → `/revoke`
- `miniapp_secret`: any long random string, updated in `.env` **and** `config.php`

Keep `data/miniapp_logins.json` (the pairing/session store) outside the web root
too — it contains live bearer tokens.

### 4. Test the backend before touching the app

```bash
BASE=https://dracosms.com/api.php

# 1. ask for a code
curl -sS -X POST "$BASE" -H 'Content-Type: application/json' \
     -d '{"action":"auth_start"}'
# -> {"ok":true,"code":"123456","key":"<40 hex>","bot":"your_bot","expires_in":1800}

# 2. send "/login 123456" to the bot in Telegram

# 3. poll until ready (repeat until status != "pending")
curl -sS -X POST "$BASE" -H 'Content-Type: application/json' \
     -d '{"action":"auth_poll","code":"123456","key":"<40 hex>"}'
# -> {"ok":true,"status":"ready","token":"<40 hex>"}

# 4. use the token
curl -sS -X POST "$BASE" -H 'Content-Type: application/json' \
     -d '{"action":"me","token":"<40 hex>"}'
# -> {"ok":true,"user":{...},"config":{...}}
```

If step 1 returns `Bot bridge unreachable`, `bridge_url` in `config.php` is wrong
or the bridge is not running. If step 3 stays `pending`, the `/login` handler did
not run — check the bot log. If step 3 says `expired` although you just sent
`/login`, the `key` was omitted or does not match step 1.

`auth_start` / `auth_poll` are rate-limited to 12 requests per minute per IP.

### 5. Build and install the APK

See *CI* above, then install `app-debug.apk`. On first launch the app shows the
6-digit code; after `/login` the native screens open with your real data.

## Configuration you will likely want to change

| Where | What | Note |
|---|---|---|
| `PortalConfig.PORTAL_URL` | your API origin | See *Connecting the app to your own bot*. |
| `app/src/main/assets/bot_brand.json` | `botId`, `botName` | Optional branding. |
| `PortalConfig.VERSION_*` | `3` / `"1.0.3"` | Keep in sync with `build.gradle.kts`. |

## API actions used

Every call is `POST https://dracosms.com/api.php` with a JSON body carrying
`action` + `token`; the reply is a flat JSON object with `ok:true` merged in
(errors are `{"ok":false,"error":"…"}`).

| Action | Used by | Request keys |
|---|---|---|
| `auth_start` / `auth_poll` | LoginActivity | `code`, `key` (poll) |
| `me` | shell | — |
| `state` | shell | `cat_v`, `page` |
| `catalog` | shell | — |
| `assign` | Get Number | `service` (**slug key**), `country` (**key**), `prefix` |
| `change` | Get Number | `prefix` |
| `release` | Get Number | `number` |
| `withdrawals` | Payment | — |
| `leaderboard` | Leaderboard | `mode` = `today` \| `weekly` \| `alltime` |

Note: `assign` expects the catalog **slug key** (e.g. `"whatsapp"`), not the
display name; `use_prefix` (unused by the UI) takes the service *name* and the
country *ISO code* instead.

## Notifications

- **OTP alert** — title `"<service> OTP: <code>"` (or `"SMS HUB OTP: <code>"`),
  body `"<phone> · Code: <code>"`, action `"Copy <code>"` → `OtpCopyReceiver`
  (clipboard label `SMSHUB_OTP`), channel `smshub_otp_alerts` (HIGH), raw
  `Notification.flags |= 0x0A`.
- **Keep-alive** — channel `smshub_live_service` (LOW), id `1001`, title
  `"SMS HUB · <botName>"` / `"SMS HUB · Live OTP Active"`.

## Security notes

- `REQUEST_INSTALL_PACKAGES` + the self-updater (`UpdateLauncher`) is a large
  attack surface and blocks Play Store distribution.
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, clipboard access and the foreground
  `dataSync` service are also flagged by Play policy.
- `network_security_config.xml` keeps `cleartextTrafficPermitted="false"`; keep
  it that way.
- Never commit `config.php`, `.env`, or the pairing/session store.

## Not verified here

This project was assembled from a decompiled APK and the live API contract and
**was not compiled** in the authoring environment (no JDK/Android SDK there).
Build it in Android Studio or CI and report any compile errors.