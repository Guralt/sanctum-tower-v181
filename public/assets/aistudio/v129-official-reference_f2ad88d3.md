# v1.29 — Official Proton VPN reference (grounded in source, 2026-11-27)

This file is the ground truth for the v1.29 fix round. Every claim below was
verified against the official sources cloned locally:
- Proton VPN Android app fork: https://github.com/Guralt/android-app (parent ProtonVPN/android-app)
- proton-core: ProtonMail/protoncore_android (main, commit 1b87f94)
- go-vpn-lib: ProtonVPN/go-vpn-lib (contains the wgAndroid Go backend)
The GitHub import into AI Studio is BROKEN (AI Studio does not recognise the
GitHub authorization on either account), so this file carries the official
evidence instead of an import.

## A. The login 401 — root cause (verified)

Our sign-in fails at Step 1 (POST /auth/v4/info) with
`{"Code":401,"Error":"Invalid access token"}`. The request itself (method,
endpoint, headers, body) was verified byte-for-byte against the official
client and is identical. The difference is the SESSION, not the request:

1. The official client creates a **credentialless session** first
   (POST /auth/v4/credentialless). `CreateLoginLessSession` /
   `PerformLoginLess` (proton-core auth/domain/usecase/) call
   `AuthRepository.performLoginLess(frames)`, which posts a
   `LoginLessRequest(Payload = frameMap)` and stores the returned
   `SessionInfo` (access token, refresh token, UID, session id). This
   session exists for unauthenticated clients and is used for API calls
   made before a real login (e.g. server list, auth info).
2. The official auth-info call is `getAuthInfoSrp(sessionId = null, username)`
   (`PerformLogin.kt`, proton-core). With a credentialless session stored,
   the API provider resolves `sessionId = null` to that session, so the
   info call carries `x-pm-uid` + `Authorization: Bearer <token>`. Without
   any session, the same call carries no token and the server answers 401
   "Invalid access token". Our app never creates a credentialless session,
   so our info call is token-less. That is the 401.
3. The official login call (Step 3) sends a `LoginRequest` whose `Payload`
   is a **challenge frame map**, NOT an empty object
   (`AuthRepositoryImpl.getFrameMap`, proton-core auth/data/.../AuthRepositoryImpl.kt):
   - map key = `"<product.framePrefix>-0"` (for the VPN app this is the
     VPN product prefix, expected `vpn-0` — confirm from the Product
     definition; do NOT guess a different key).
   - value = `ChallengeFrame.Device.build(context)` when no challenge
     frames were issued yet, else `ChallengeFrame.Username.from(context, frames[0])`.
   - `ChallengeFrame.Device` serialised field names (proton-core
     challenge/data/.../frame/ChallengeFrame.kt):
     `v` (version), `appLang`, `timezone`, `deviceName` (Long),
     `regionCode`, `timezoneOffset` (Int), `isJailbreak` (rooted),
     `preferredContentSize` (font size), `storageCapacity` (Double),
     `isDarkmodeOn`, `keyboards` (list of input-method ids).
     Build it from the Android device context (app language, timezone,
     model, region, timezone offset, rooted check, font size, storage,
     night mode, input methods). Our v1.28 sends `"Payload": {}` — empty.
     That must become the Device frame map.
4. `PerformLogin` wraps the login call in
   `challengeManager.useFlow(challengeConfig.flowName) { frames -> ... }` —
   the ChallengeManager supplies frames (Device frame by default; if the
   server issues a specific challenge, those frames are solved/presented
   through it). Implement the Device-frame path first. If the server
   returns a challenge the client cannot solve, surface it as a clear
   error/toast instead of failing silently.

### Login fix (v1.29)
- Add a credentialless-session step: POST /auth/v4/credentialless with
  `{"Payload": {"<prefix>-0": <Device frame>}}`, using the exact Device
  frame fields above. Store the returned session (access token, refresh
  token, UID, session id) in the vault (same encrypted storage as login
  tokens). Do this at VPN-screen start (or immediately before the first
  login attempt) so a session exists before any API call.
- Attach that session to API calls: send `x-pm-uid` + `Authorization:
  Bearer <access token>` on the auth-info call (and all later API calls)
  whenever a session is stored. Keep the existing non-VPN routing
  (v1.28) for these calls.
- Step 3 (login): send the Payload as the Device frame map (same frame
  map as the credentialless call), not `{}`. Keep SRPSession always sent
  (v1.28 fix) and the rest of Step 3 unchanged.
- Keep the 401/405/5003 diagnostics and the existing SRP implementation.
  Do not change the app version header (android-vpn@5.21.57.0+play) or the
  User-Agent — both were verified exact against the official client
  (`VpnApiClient.kt` in the fork: appVersionHeader =
  `"<clientId>@<VERSION_NAME><STORE_SUFFIX>"`, clientId `android-vpn`,
  STORE_SUFFIX `+play` for the Play flavour; userAgent =
  `ProtonVPN/<VERSION> (Android <release>; <BRAND> <MODEL>)`).

## B. The .conf tunnel connects but no data flows (verified)

Symptom (device test, v1.28): tunnel shows PROTECTED, but the device has
NO internet while connected and the traffic counter stays 0 B everywhere.
The UI "Exit IP" (134.82.69.5) is only the .conf endpoint IP
(`profile.endpoint.substringBefore(":")`) — it is NOT proof that the
WireGuard handshake completed. State CONNECTED only means `wgTurnOn`
returned >= 0 (device created + config parsed).

Verified against go-vpn-lib `WgTurnOn` (wgAndroid/api-android.go):
- Signature: `WgTurnOn(interfaceName, tunFd, settings, socketType,
  socketProtector, allowedSrcAddresses, serverNameStrategy)`.
  It creates the TUN from the fd, builds the std net bind with the
  server-name strategy, creates the device with the allowed source
  addresses, then `device.IpcSet(settings)` (wireguard-go IPC format).
- Our call matches this signature. Our config string matches the IPC
  format: `private_key`/`public_key` as lowercase hex (our
  `KeyConversion.toHex` is correct: base64 decode then lowercase hex),
  `endpoint=<ip>:51820`, `persistent_keepalive_interval=25`,
  `replace_allowed_ips=true`, `allowed_ip=` per entry.
- Our Builder routes (0.0.0.0/0, plus ::/0 when IPv6) and DNS (10.2.0.1)
  are correct. The .conf endpoint is an IP (134.82.69.5:51820), not a
  hostname, so there is no hostname-resolution problem.
- ONE clear difference from the official path: our code calls
  `builder.setBlocking(true)`. The official WireGuard backend (wireguard-
  android GoBackend path used by the Proton app) does NOT set blocking
  mode — the default is non-blocking. Remove `setBlocking(true)`.

### Tunnel fix (v1.29)
- Remove `builder.setBlocking(true)` from `establishImportedProfileTunnel`
  (and from `establishProtonTunnel` if it sets it too) — leave the default
  non-blocking mode, as the official backend does.
- Verify the two remaining `wgTurnOn` arguments against the official call:
  `allowedSrcAddresses` (we pass the interface address without mask,
  e.g. "10.2.0.2" — confirm this is the format the official backend
  passes) and `serverNameStrategy` (we pass 0 — confirm 0 is the correct
  strategy for a plain IP endpoint).
- Add handshake diagnostics: surface whether the WireGuard handshake
  actually completes (go-vpn-lib exposes handshake state via the
  device's HandshakeStateChan; at minimum, log/observe it and show a
  distinct status/error if the handshake never completes, instead of
  showing PROTECTED with no traffic). Do not leave the user guessing.
- Keep everything else in the tunnel path unchanged (routes, DNS, MTU
  1280, keepalive 25, split-tunnel disallow of our own package).

## C. Traffic counter (verified)

`SanctumVpnService.startStatsTracker()` measures only Sanctum Tower's own
UID packets (`TrafficStats.getUidRxBytes/TxBytes(Process.myUid())`,
sampled at connect, polled every 2 s). It does NOT measure tunnel
throughput, and it reads 0 forever if per-UID stats are unsupported on
the device. Fix: report the tunnel's own byte counts (from the WireGuard
backend statistics/UAPI) instead of the app UID counter. Keep the same
UI line ("Traffic: ↓ … ↑ …") and the same 2 s update cadence.

## D. Round rules (unchanged)
- Version: bump to **30 / 1.29** in app/build.gradle.kts. Verify
  `applicationId` stays `com.sanctum.tower` before finishing.
- Display name stays Sanctum Tower; VPN branding stays "Mirage Protocol";
  UI fully English; glass Night theme, no blur.
- Do NOT build in AI Studio. Code changes only. Do NOT add new
  permissions. Do NOT embed any keys or credentials in the APK.
- The .conf file the user tested contains a PrivateKey — it is NOT in
  this bundle and must never be reproduced, stored, or uploaded.
- This is a DIRECT IMPLEMENTATION round (user instruction). Implement
  sections A, B and C above, then verify (0 errors, 0 warnings) and
  report the changed files.
