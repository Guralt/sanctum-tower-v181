# Mirage Shield — local DNS blocker (NetShield versi kita) — Plan v1.30

Date: 2026-11-27. Status: PLAN (discuss before implementing — Plan mode default).
Goal workspace: `~/workspace/sanctum-tower/`.

## 1. Why

Sensei's situation (2026-11-27 22:08 WIB, v1.29 device test):
- The WireGuard tunnel works (.conf import, traffic moving, internet works).
- Proton login still fails (401 on guest-session creation), so server-side
  NetShield cannot be enabled — and there is no clarity whether it is active.
- Sensei is on public WiFi with zero security and wants NetShield's
  ad/tracker blocking **plus the visibility** (what got blocked).
- Custom DNS is possible, but it gives no blocking feedback.

Mirage Shield is our own NetShield: a **local, on-device DNS filter**
that works **without any Proton login** and shows exactly what it blocks.
It is the counterpart to Mirage Protocol (the VPN), not a replacement for
server-side NetShield — the existing NetShield card stays for when login
works.

Name: **Mirage Shield** (companion to Mirage Protocol).

## 2. How it works (architecture)

Recommended approach — **local DNS proxy + VpnService DNS routing**
(the same architecture Blokada / RethinkDNS / AdGuard for Android use).
NOT TUN packet inspection (rejected: far more complex, and it conflicts
with the WireGuard backend owning the TUN fd).

Components (new package `com.sanctum.tower.shield.*`):

1. **Local DNS proxy** (Kotlin, no external DNS library — keeps the APK lean).
   Listens on UDP (DNS is ~always UDP for app queries). Parses the DNS
   question section, builds responses. TCP DNS queries are forwarded
   upstream unchanged (v1 scope: UDP proxy + TCP passthrough).
2. **VpnService DNS routing.** `SanctumVpnService`'s `VpnService.Builder`
   sets the proxy as the DNS server (`addDnsServer`). The system then
   sends all DNS queries to our proxy, which decides per query:
   - **Blocked** (domain in blocklist): answer locally with NXDOMAIN,
     record the block (domain, category, time), increment counters.
     Nothing leaves the device for that query.
   - **Allowed**: forward to the upstream DNS and relay the answer back.
3. **Upstream DNS** (configurable, in order):
   - Tunnel up: Proton DNS `10.2.0.1` (same as today).
   - Custom DNS set by the user: that DNS (filtering still applies first).
   - Otherwise: system default DNS.
   This is also what "DNS off" means in the Proton app (use Proton's DNS
   so it can filter). In Mirage Shield the filtering happens locally
   BEFORE the upstream, so it works with any upstream.
4. **Two running modes:**
   - **With tunnel up:** Shield sits in front of the tunnel's DNS.
     DNS queries go: app → proxy (filter) → upstream via tunnel.
   - **Standalone (tunnel down):** the VpnService runs in DNS-only mode —
     the TUN is established with a route ONLY for the DNS proxy address
     (not `0.0.0.0/0`), so only DNS goes through the app and all other
     traffic bypasses the VPN untouched. This is the main value on
     public WiFi when Sensei is not on the VPN.
5. **Blocklist engine.** Domains loaded into an in-memory `HashSet`
   (O(1) lookup). Suffix matching: a query for `ads.example.com` is
   blocked if `example.com` or `ads.example.com` is listed (covers
   subdomains without listing each one).
6. **Implementation note (verify on device):** the proxy address.
   Preferred: loopback `127.0.0.1` (simplest, works on most devices).
   Fallback if loopback DNS does not work on the Vivo Y20 / Android 11:
   a TUN-routed fake DNS IP (e.g. `10.111.222.1`) with an explicit
   `addRoute` for it, proxy bound to that IP. The implementation must
   try loopback first and fall back, and the device test must confirm
   which one works.

## 3. Blocklists (verified live 2026-11-27)

Sensei's concern: a small/stale list is unconvincing vs Proton's.
Answer: use the same public lists AdGuard / Pi-hole / uBlock Origin use
— large, maintained, updated continuously. Verified just now:

| List | Entries | Size | Format | URL |
|---|---|---|---|---|
| **Hagezi Ultimate (onlydomains)** — FULL MODE main | **283,550 domains** | 5.7 MB | plain domain per line | `https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/ultimate-onlydomains.txt` |
| Hagezi Pro (onlydomains) | 240,536 domains | 4.9 MB | plain domain per line | `.../wildcard/pro-onlydomains.txt` |
| StevenBlack Unified Hosts | 81,677 entries | 2.5 MB | hosts (`0.0.0.0 domain`) | `https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts` |
| AdGuard DNS filter — TRACKER source | 197,298 rules | 4.8 MB | AdBlock (`\|\|domain^`) | `https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt` |
| Hagezi TIF medium (onlydomains) — MALWARE source | 269,470 domains | 4.9 MB | plain domain per line | `.../wildcard/tif.medium-onlydomains.txt` |

- **Sensei's answer to Q1 (2026-11-27 22:40 WIB): "Paling lengkap paling
  bagus, semua sumber juga gak ada masalah."** Full mode therefore uses
  ALL sources combined and deduplicated: Hagezi Ultimate + StevenBlack +
  AdGuard DNS filter. Hagezi Pro stays available as a lighter alternative
  to Ultimate.
- Hagezi Pro/Ultimate description (from the list itself): "Blocks ads,
  trackers, metrics, telemetry, phishing, malware, scams, fakes,
  cryptojacking."
- **Category lists (for the four modes, §4):**
  - Malware → Hagezi TIF **medium** (269,470 domains). The full TIF
    (1,307,249 domains, 23 MB) was checked and rejected as too heavy
    for a phone; medium is the right size.
  - Trackers → AdGuard DNS filter (197,298 rules) — AdGuard's DNS-level
    tracking-protection list. It may also catch some ads; acceptable,
    since the full mode blocks ads anyway. (EasyPrivacy was tried as an
    alternative tracker source but its download failed from both
    easylist.to and the GitHub mirror — not used.)
  - Full → all sources above, deduplicated.
- **Format handling:** plain domains (as-is); hosts format (strip the
  `0.0.0.0` / `127.0.0.1` prefix); AdBlock-style (`||domain^` → domain,
  and `@@` exception rules must be respected, not treated as blocks).
- **Storage:** downloaded to the app's private storage — NOT bundled in
  the APK (keeps the APK small and the list fresh). A small bundled
  fallback list ships in the APK so Shield works offline on first enable.
- **Updates:** manual "Update now" button + automatic update on a
  **user-settable interval from 1 to 7 days** (Sensei's answer to Q5,
  2026-11-27 22:40 WIB; default 7 days / weekly). Plain HTTPS GET from
  the lists' official URLs — no user data is sent. The UI shows list
  size (domain count) and last-updated date, so freshness is visible.

## 4. Modes — FOUR modes (Sensei's answer to Q4, 2026-11-27 22:40 WIB)

Sensei asked for four modes, not three:
- **Off** — Shield disabled, DNS passes through unfiltered.
- **Block malware only** — TIF medium list only.
- **Block malware & trackers** — TIF medium + AdGuard DNS filter.
- **Block malware, ads & trackers** — all sources combined (§3).
- Recommended default when Shield is enabled: the full mode (matches
  the NetShield option Sensei already selected in the app).

## 5. Blocked answer — NXDOMAIN (Q3)

Sensei did not understand this choice (2026-11-27 22:40 WIB), so the
plan takes the recommended default and explains it in plain terms:
when an app asks "what is the address of ads.example.com?", Shield can
answer in two ways — **NXDOMAIN** ("this domain does not exist", the app
immediately gives up and moves on: clean, fast, no hanging) or
**0.0.0.0** (a fake empty address, which can make some apps wait/hang
briefly before giving up). **Default: NXDOMAIN.** No user decision
needed; it can be changed later if wanted.

## 6. UI (Protection & Routing, Night glass, fully English)

New **Mirage Shield** card next to the NetShield card, clearly labelled
so the two are not confused:
- NetShield card: "Server-side (Proton) — needs login" (existing).
- Mirage Shield card: "On-device — works without login".
- Toggle on/off, mode radio (the **4 options** of §4).
- List info: active lists, domain count, last-updated date,
  "Update now" button with progress + result, and an **update-interval
  setting (1–7 days, default 7)** — Sensei's answer to Q5.
- Stats (the visibility Sensei wants): total blocked, blocked today,
  blocked by category (ads / trackers / malware), and a "Recently blocked"
  list (domain + time) with a one-tap **Allow** per entry (false-positive
  fix) and a **Clear** action.
- Allowlist management: user-added domains that always bypass the block
  (allowlist wins over the blocklist).
- Silent-apply rule still holds: no success toasts; the UI state shows
  the result. Errors only on real failure.

## 7. Privacy

- All filtering happens **on-device**. Blocked queries never leave the
  device. Allowed queries go only to the chosen upstream DNS.
- List downloads are plain HTTPS GETs of public files (no account, no
  user data sent). No analytics, no trackers — consistent with Sanctum
  Tower's stance.
- Stats are stored locally only (vault/database), never uploaded.

## 8. Interaction with existing features

- **Custom DNS:** upstream becomes the custom DNS; filtering still
  applies first. (This is why Shield works with any upstream, unlike
  server-side NetShield which needs Proton's DNS.)
- **Split Tunneling:** apps excluded from the VPN bypass the VPN — and
  therefore the filter — for their traffic including DNS. Expected;
  note it in the UI help text.
- **Kill Switch / Always-on:** unaffected.
- **Tunnel up/down:** both work (see §2.4). Standalone DNS-only mode is
  a headline capability, not an afterthought.
- **NetShield (server-side):** untouched. When login eventually works,
  both can run; Shield filters first locally, NetShield filters at the
  server. No conflict.

## 9. Performance / battery

- The proxy handles DNS packets only (tiny, infrequent vs data traffic).
- Blocklist lookup is a HashSet O(1) + suffix walk (a few steps).
- 240k domains in memory is a few MB — acceptable; no disk read per query.
- Expected impact: negligible battery, no measurable latency (local
  answer for blocked domains is faster than a round trip).

## 10. Scope — v1.30 (complete core)

Mirage Shield (the core of v1.30):
- Local DNS proxy (UDP + TCP passthrough) + VpnService DNS routing.
- All sources combined for the full mode (§3): Hagezi Ultimate +
  StevenBlack + AdGuard DNS filter, deduplicated; TIF medium for
  malware mode; AdGuard DNS filter for the tracker mode.
- 4 modes (§4), on/off toggle, NXDOMAIN answers (§5), stats (total /
  today / per-category), recently-blocked list with one-tap Allow,
  allowlist management, manual update + auto-update on a user-settable
  1–7 day interval (default 7).
- Standalone DNS-only mode (tunnel down) + with-tunnel mode.
- Loopback proxy with TUN-routed fake-IP fallback (§2.6).
- Version bump to 31 / 1.30, applicationId unchanged (com.sanctum.tower).
- Device test on Sensei's Vivo Y20 must confirm: loopback vs fake-IP,
  blocking works with tunnel up and down, stats move, no internet breakage.

Plus the App Inspector improvements Sensei asked for (§13–§16):
- Tracker detection fix (§14): Exodus 428-tracker database, all matched
  components shown per tracker, TRACKER badge on component rows.
- Signatures tab completeness (§15): SHA-384 + SHA-512 fingerprints,
  public-key + signature details, SourceStamp certificate + Verified
  status, extensions.
- App ops / Uses permissions styling (§16): red border on dangerous
  entries, "permission" + package + group metadata on App ops rows,
  small "⚑ ..." flag text instead of a chip.
- Toggle-position bug fix (§17): Uses permissions list sorted by name
  only, so toggling off→on no longer moves the item to the top.

Explicitly NOT in v1.30 (later, if wanted):
- Per-app blocking stats (needs UID attribution via /proc/net — complex).
- User custom block rules (beyond the allowlist) and list import/export.
- AdGuard DNS filter as an extra source (needs AdBlock-rule parsing).
- Statistics charts / history beyond the recent list.

## 11. Version note

Shield is the next version: **v1.30 (versionCode 31)**. The login
cookie fix is a separate track (v1.31, or merged into v1.30 if its
investigation concludes first) — it must not delay Shield, and Shield
must not depend on login working.

## 12. Answers from Sensei (2026-11-27 22:40 WIB) — all 5 answered

1. **Default list:** all sources ("Paling lengkap paling bagus, semua
   sumber juga gak ada masalah") — full mode uses Hagezi Ultimate +
   StevenBlack + AdGuard DNS filter, deduplicated (§3).
2. **Standalone mode:** yes ("Boleh saja").
3. **Blocked answer:** Sensei did not understand this choice — plan
   takes the recommended default **NXDOMAIN** (§5), no decision needed.
4. **Modes:** FOUR — Off / malware / malware & trackers /
   malware, ads & trackers (§4).
5. **Updates:** auto-update with a **user-settable interval, 1–7 days**
   (default 7), plus manual "Update now" (§3, §6).

Ready for the implementation round (direct implementation, Gemini 4
Hydrogen, as for v1.29) once Sensei gives the go-ahead.

## 13. Related: App Inspector tracker scanner (already exists)

Sensei asked (2026-11-27 22:40 WIB) whether tracker detection on
installed apps is possible, whether Sanctum Tower has the permission,
and noted AppManager has it — thinking it was forgotten in the
App Inspector. **It is already there** (AppManager merge Phase 4, v1.5):
- `app/src/main/assets/trackers.json` — 40 bundled signatures.
- `scanner/TrackerDatabase.kt` + `scanner/ApkScanner.kt` — reads the
  installed app's APK directly (`applicationInfo.sourceDir` +
  splitSourceDirs, plain `ZipFile` read) and scans the dex for tracker
  signatures. **No root, no Shizuku, no special permission needed:**
  APK files under `/data/app` are world-readable, and listing apps uses
  the package-manager role the app already has.
- UI: App Details → **"Trackers & Libraries" tab** (TAB_TRACKERS) —
  tab title shows the count, each entry shows name, category and the
  matched signature (tap to copy).
- Why Sensei may not have noticed it: it lives inside App Details
  (per-app, on demand), not in the main app list — and 40 signatures is
  thin coverage vs Exodus Privacy's full database (~300+ trackers), so
  many apps show few or no trackers.
- Follow-up (proposed, NOT in v1.30 scope unless Sensei asks):
  update the signature database to the full Exodus list and/or show a
  tracker count badge in the main app list. Complementary to Mirage
  Shield: the scanner finds trackers statically inside an APK; Shield
  blocks their network calls live.

## 14. Related: tracker detection fix (from Sensei's comparison, 2026-11-27 22:47 WIB)

Sensei compared Sanctum Tower's App Inspector with AppManager on
Google Play Games and found ours lacking. Verified from AppManager's own
source (fork Guralt/AppManager, `app/src/main/res/values/trackers.xml`):

- **For this app, both found the SAME 2 tracker families** (Google AdMob
  + Google Firebase Analytics). The "2 vs 5" is a DISPLAY difference:
  AppManager's dialog lists every matched *component* (3 measurement
  components + AdActivity + AnalyticsService = 5), while Sanctum Tower
  groups them into 2 tracker entries showing one signature each.
- **The real gap is the database:** Sanctum Tower `trackers.json` has
  **40** signatures; AppManager's `trackers.xml` has **1,978 items
  (1,658 unique)** — and the Exodus Privacy API (verified live
  2026-11-27) lists **432 trackers (428 with code signatures)**.
  On other apps AppManager genuinely detects far more families.
- **Fix (proposed for v1.30, alongside Shield):**
  1. Replace the 40-signature database with the Exodus-derived one:
     428 named, categorized trackers (588 code signatures) — reference
     file `~/workspace/sanctum-tower/trackers-exodus-428.json`
     (69,428 bytes, same format as the current `trackers.json`, so it
     is a drop-in replacement for `TrackerDatabase`).
  2. Show ALL matched components under each tracker entry (like
     AppManager's dialog), instead of one signature per tracker — so
     the count is informative and the comparison looks right.
  3. **TRACKER label on component rows (Sensei, 2026-11-27 22:48 WIB):**
     in App Details, any component (Services, Activities, Receivers,
     Providers) whose class matches a tracker signature gets a
     **TRACKER badge** on its card, like AppManager's (orange border +
     TRACKER tag, top-right). Single implementation point:
     `ComponentAdapter` (`ui/details/AppDetailsAdapters.kt:49`), used
     by `renderComponentTab` for all four component tabs
     (`AppDetailsFragment.kt:233-236`); match each component class
     against the same `TrackerDatabase` index the scanner uses.
  4. Optional extra (needs care): also import AppManager's 1,658 raw
     signatures as a detection supplement — reference file
     `~/workspace/sanctum-tower/trackers-appmanager-signatures.txt`.
     Caution: that list contains generic relative patterns
     (e.g. `.BannerActivity`, `.InterstitialActivity`) that can cause
     false positives if matched naively; the matcher must handle them
     the way AppManager does.
- Note: AppManager's dialog shows only raw component class names (no
  tracker names); Sanctum Tower's UI (name + category + signature) is
  nicer — the fix keeps our UI and upgrades the data + the component
  listing.

## 15. Related: Signatures tab completeness (from Sensei's comparison, 2026-11-27 22:52 WIB)

Sensei compared Sanctum Tower's Signatures tab with AppManager's on
Discord and found ours less complete. Verified against our code
(`CertificateEntry` in `ui/details/AppDetailsModel.kt:86`, built in
`AppDetailsViewModel.kt:883` from `SigningInfo` via `CertificateFactory`,
hashes via `hashBytes`):

- **What AppManager shows that we do not:**
  1. **"Verified" status** — "SourceStamp verified and identified to
     be from Google Play", with the signature schemes (v2, v3).
  2. **Five checksums** — MD5, SHA-1, SHA-256, SHA-384, SHA-512.
     We show only three (MD5, SHA-1, SHA-256).
  3. **Signature details** — algorithm + OID + raw signature bytes.
  4. **Public key details** — algorithm, format (X.509), exponent
     (65537), modulus (hex).
  5. **SourceStamp certificate** — a second certificate (Subject
     CN=Android, OU=Android, O=Google Inc., issued 2020, expiry 2050)
     with its own checksums, signature and public key. We show
     "Signatures (1)" — only the signer cert.
  6. **Certificate extensions** — e.g. non-critical basicConstraints.
- **Fix (proposed for v1.30, alongside Shield + tracker fix):**
  1. Add SHA-384 + SHA-512 fingerprints — trivial, `hashBytes` is
     already generic (just call it with "SHA-384" / "SHA-512").
  2. Add public-key details + signature OID + raw signature hex —
     all available from the `X509Certificate` object already in hand
     (`cert.publicKey` — RSAPublicKey modulus + publicExponent;
     `cert.sigAlgOID`; `cert.signature`).
  3. Add the SourceStamp certificate — it lives in the same APK
     Signing Block our `ApkSignatureSchemeScanner` already parses
     (v2 block 0x7109871a, v3 0xf05368c0, v3.1 0x1b93ad61); the
     SourceStamp block (ID 0x6dff800f — confirm against AOSP/apksig)
     holds the stamp certificate. Extend the scanner to extract it
     and show it as a second certificate entry.
  4. Add the "Verified" status — verify the SourceStamp certificate
     against the known Google Play stamp key (hardcoded expected
     fingerprint, as AppManager does) and show "Verified / SourceStamp
     verified and identified to be from Google Play" on match.
  5. Show non-critical extensions (from `cert.nonCriticalExtensionOIDs`
     / `getExtensionValue`) — minor, include if cheap.

## 16. Related: App ops / Uses permissions styling (from Sensei, 2026-11-27 22:59 WIB)

Sensei compared Sanctum Tower's Uses permissions tab with AppManager's
App ops tab (Discord) and asked for AppManager's treatment. Verified
against our code (`AppOpEntry` in `permission/PermissionModels.kt:62`,
`AppOpsAdapter` / `UsesPermissionsAdapter` in
`ui/details/AppDetailsAdapters.kt:1010` / `:758`):

- **Red border on dangerous entries** — AppManager gives a red border
  to cards whose flag includes "dangerous" (CAMERA, COARSE_LOCATION).
  Our data already carries it: `AppOpEntry.isDangerous` and
  `PermissionEntry.isDangerous` both exist — they are just not used for
  the border. Fix: apply a red border (same treatment as AppManager)
  on App ops rows and Uses-permissions rows where `isDangerous` is true.
- **Missing fields on App ops rows** — AppManager shows per op:
  "Permission name: android.permission.CAMERA", "Package name: android",
  "Group: android.permission-group.UNDEFINED". Our `AppOpHolder` binds
  only number, title, description, meta (mode/duration), switch, mode
  badge. Fix: add the three metadata lines. Label per Sensei:
  **"permission"** (shortened, not "Permission name") and **"package"**
  (shortened, not "Package name", 2026-11-27 23:02 WIB). Data plumbing:
  `AppOpEntry` does not yet carry the linked permission — the
  op→permission mapping must be supplied by the extractor
  (`AppOpEntryExtractor` / `PermissionManager`); the group comes from
  `PermissionInfo.group` of the linked permission; the package from
  the permission's defining package.
- **Small flag text (not a chip)** — AppManager shows the flags as a
  small line "⚑ dangerous|instant|revoked" under the description.
  Our Uses-permissions rows show them as a red chip
  (`permToggleFlagsBadge`); our App ops rows show no flag line at all.
  Fix (both tabs): show the flags as small text with a flag glyph
  (⚑) prefix, like AppManager's, instead of a chip. Flags come from the
  linked permission's `protectionLevelString`.

## 17. Bug: toggle moves the item (from Sensei, 2026-11-27 23:00 WIB)

Sensei: "saat toggle off menjadi on jangan ubah posisi nya. Soalnya
tadi saat camera kucoba allow malah pindah keatas" — toggling CAMERA
from off to on moved the item to the top of the list.

Root cause (verified in code): `extractPermissions` in
`AppDetailsViewModel.kt:821` sorts the Uses permissions list by
**granted first**, then name:

```kotlin
}.sortedWith(compareBy({ !it.isGranted }, { it.simpleName }))
```

When the toggle flips `isGranted` to true, the next reload re-sorts
and the item jumps to the top of the granted group. (The App ops list
does NOT have this problem — `loadAppOps` returns the catalog order,
`sortedBy { it.opCode }`, which is stable.)

Fix: sort the Uses permissions list by name only (`simpleName`), so
the order is stable and a toggle only changes the item's state in
place (DiffUtil keeps it in position). Apply the same rule everywhere
a toggle changes state: never sort a list by a mutable state field
(granted/mode) — sort by a stable key (name / op code) only.