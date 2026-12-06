# Sanctum Tower — AppManager Merge Plan

## Executive Summary
This document establishes the official phased merge architecture for incorporating capabilities from **AppManager** (v4.1.1, fork `Guralt/AppManager`, upstream `MuntashirAkon/AppManager`) into **Sanctum Tower v1.0** (package `com.sanctum.tower`, based on Hail v1.11.0).

Sanctum Tower is a specialized, privacy-hardened, freeze-centric application manager featuring a Blue Archive Night glass UI (zero blur), complete offline operation (zero `android.permission.INTERNET`), and multiple privilege tiers (Shizuku, Root, Device Owner, Dhizuku, Island, Privileged System App). 

The goal of this merge is **not** to morph Sanctum Tower into an unwieldy Swiss Army knife, but to strategically elevate it into an **analytical and batch management powerhouse** while retaining 100% of its existing freeze/unfreeze logic, performance, and security posture.

---

## 1. Grounding in Sanctum Tower Architecture

### 1.1 Current Baseline
- **Build & Module Configuration**:
  - Single-module Android project (`app/build.gradle.kts`, `settings.gradle.kts`).
  - Namespace & Application ID: `com.sanctum.tower`.
  - SDK Targets: `minSdk = 23`, `compileSdk = 36`, `targetSdk = 36`.
  - Toolchain: Kotlin 2.3.21, AGP 9.2.1, Java 21 (`jvmToolchain(21)`).
  - Shrinking & Proguard: Release build uses R8 (`isMinifyEnabled = true`, `isShrinkResources = true`).
  - System App Readiness: `androidResources.noCompress += "dex"`.
  - UI Scaffolding: Android ViewBinding, XML layouts with Material Components (`com.google.android.material:material:1.13.0`), Navigation Component (`androidx.navigation:2.9.6`), Insetter for system bars, and Jetpack Compose runtime enabled.
- **Working Modes & Privileged IPC**:
  - `HPackages`: PackageManager wrapper, hidden API bypass via `org.lsposed.hiddenapibypass:hiddenapibypass:6.1`.
  - `HShizuku`: IPC binder wrapper interfacing directly with `IPackageManager`, `IActivityManager`, `IAppOpsService`, and `IInputManager`.
  - `HShell`: Root shell execution engine (`su`).
  - `HPolicy`: Device Policy Manager controller (`dpm`) for Device Owner actions.
  - `HDhizuku`: Delegated Device Owner IPC interface.
  - `AppManager.kt`: Unified working-mode dispatcher routing freeze/unfreeze/uninstall operations.
- **UI Screen Structure**:
  - `MainActivity`: Hosts `NavHostFragment` bound to `mobile_navigation.xml`.
  - `nav_home` (`HomeFragment` / `HomeAdapter`): Tagged groups and fast batch freeze/unfreeze.
  - `nav_apps` (`AppsFragment` / `AppsAdapter`): Installed package grid/list, real-time search, filter toggles, context menu (details, APK extraction, uninstall, reinstall).
  - `nav_settings` (`SettingsFragment`): Working mode selector, auto-freeze timing, biometric lock, theme controls.
  - `nav_about` (`AboutFragment`): Version info (1.0 / 1), plain-text GPL-3.0 attribution to Hail without external links.
- **Privacy & Security Constraints**:
  - `android.permission.INTERNET` is **strictly absent** from `AndroidManifest.xml`.
  - No analytics SDKs, crash loggers, or telemetry.
  - No external platform links or browser-launching intents.

### 1.2 AppManager v4.1.1 Structural Contrast
| Characteristic | Sanctum Tower Baseline | AppManager v4.1.1 Source | Merge Resolution |
| :--- | :--- | :--- | :--- |
| **Modules** | Single module (`app`) | Multi-module (`app`, `libcore`, `libserver`, `server`, `hiddenapi`, `libopenpgp`) | Port selectively into single `app` module; do NOT import `libserver` or `libopenpgp`. |
| **Primary Language** | 100% Kotlin | Mostly Java with some Kotlin | Port code into idiomatic Kotlin in `com.sanctum.tower.*` to maintain clean null-safety and coroutine integration. |
| **Privilege Model** | Shizuku, Root shell, Device Owner, Dhizuku | Custom standalone root/ADB binder server (`libserver`/`server`) | **Reuse Sanctum Tower's Shizuku & Root engines.** Do NOT port AppManager's daemon server. |
| **Hidden APIs** | `HiddenApiBypass` (runtime reflection) | Compile-time stub classes (`hiddenapi` module) | Leverage existing `HiddenApiBypass` and `ShizukuBinderWrapper`. |
| **Network Features** | 100% Offline (no INTERNET permission) | VirusTotal, Pithus, Exodus, F-Droid repo scraper | **Strictly Exclude** all network queries, HTTP clients, and external URL handlers. |
| **Min SDK** | `minSdk 23` (Android 6.0 Marshmallow) | Mixed minSdk across submodules | Guard all modern APIs (Android 7.0–16) with runtime SDK level checks (`HTarget`). |

---

## 2. Evaluation of Candidates & Recommended Phases

### 2.1 Candidate Evaluation Matrix
| Candidate | Functional Value | Architectural Fit | Recommended Status |
| :--- | :--- | :--- | :--- |
| **App Details (Inspector)** | **Highest**: In-depth inspection of components, signatures, APKs, permissions | Plugs into `AppsFragment` item click / context menu | **Phase 1 (Top Priority)** |
| **Split APK Backup (`apk`)** | **High**: Full support for `.apks` bundles (Base + Config splits) | Upgrades existing single-APK extraction in `AppsFragment` | **Phase 2** |
| **Batch Operations (`batchops`)** | **High**: Multi-select batch freeze/unfreeze/uninstall in all-apps list | Complements `HomeFragment` tag batching | **Phase 3** |
| **Offline Scanner (`scanner`)** | **High**: Static DEX & native `.so` tracker detection without internet | Embeds directly into App Details screen | **Phase 4** |
| **Permission & AppOps Manager** | **Medium-High**: Inspect & toggle permissions/AppOps via Shizuku/Root | Plugs into App Details & batch actions | **Phase 5** |
| **Component Blocking (`rules`)** | **Medium**: Disable individual receivers/services within an app | Advanced control; requires Shizuku/Root | **Phase 6** |
| **Running Apps (`runningapps`)** | **Medium**: Real-time process monitor & memory consumption | New tab or tool screen | **Phase 7** |
| **Usage Statistics (`usage`)** | **Medium**: Storage breakdowns (cache/data) and screen time | Plugs into App Details; uses existing permission | **Phase 8** |
| **Debloat Catalog (`debloat`)** | **Low-Medium**: Curated OEM lists for safe freezing | Feeds into `AppManager.setListFrozen()` | **Phase 9** |
| **One-Click Operations (`oneclickops`)** | **Low**: Aggregate optimization macros | Reuses batch operations engine | **Phase 10** |

---

### 2.2 Explicit Skip List (Features Out of Scope)

The following components from AppManager are **strictly excluded** from Sanctum Tower:

| Excluded Component | AppManager Source | Reason for Exclusion |
| :--- | :--- | :--- |
| **File Manager** | `fm`, `io.github.muntashirakon.AppManager.fm` | Out of scope. Sanctum Tower is an application freezer/manager, not a file explorer. Avoids storage permission bloat and redundant maintenance. |
| **Terminal Emulator** | `terminal`, `adb` | Out of scope. Heavy native PTY dependency (`libpty.so`); duplicates dedicated terminal tools like Termux. |
| **Code / Manifest Editor** | `editor`, `dex` | Out of scope. Requires heavy decompilation dependencies (Baksmali, Dexlib2, ANTLR) that would inflate APK size by >25MB. |
| **OpenPGP & Crypto Backups** | `libopenpgp`, `backup.crypto` | Out of scope. Adds complex key management UI and heavy native cryptographic libraries. Unencrypted SAF `.apks` bundles are sufficient. |
| **Logcat Viewer** | `logcat` | Out of scope. Developer-centric debugging tool requiring persistent background log streaming and buffer caching. |
| **Magisk / KernelSU Module Manager** | `magisk` | Out of scope. Systemless module management belongs in root managers. Sanctum Tower already provides its own Xposed hook (`LaunchAppHook.kt`). |
| **Intent / Activity Interceptor** | `intercept` | Out of scope. Requires intercepting system intent dispatches via global background listeners, adding stability risks. |
| **SSAID & Android ID Changer** | `ssaid` | Out of scope. Device ID spoofing carries high risk of bootloops, play integrity failures, and app state corruption. |
| **Shared Preferences & DB Editor** | `sharedpref` | Out of scope. Modifying private app databases/XML directly can corrupt target app schemas and state. |
| **Online Lookups (VirusTotal, Pithus, Exodus)** | `scanner.online`, `net` | **Strictly Prohibited.** Violates Sanctum Tower's core offline privacy mandate (zero `INTERNET` permission). |
| **Standalone Root/ADB Daemon Server** | `server`, `libserver`, `ipc`, `runner` | Out of scope. Sanctum Tower already has battle-tested Shizuku (`rikka.shizuku.api`), Root shell (`HShell`), and Device Owner (`HPolicy`) integrations. |

---

## 3. Phased Implementation Plan

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                       Sanctum Tower — Phased Roadmap                        │
└─────────────────────────────────────────────────────────────────────────────┘
                                       │
            ┌──────────────────────────┴──────────────────────────┐
            ▼                                                     ▼
 ┌──────────────────────┐                              ┌──────────────────────┐
 │ Phase 1: Inspector   │                              │ Phase 2: Split APK   │
 │ App Details Viewer   │                              │ .apks Export Engine  │
 └──────────────────────┘                              └──────────────────────┘
            │                                                     │
            └──────────────────────────┬──────────────────────────┘
                                       │
            ┌──────────────────────────┴──────────────────────────┐
            ▼                                                     ▼
 ┌──────────────────────┐                              ┌──────────────────────┐
 │ Phase 3: Batch Ops   │                              │ Phase 4: Scanner     │
 │ Multi-select Actions │                              │ Offline Trackers/Libs│
 └──────────────────────┘                              └──────────────────────┘
            │                                                     │
            └──────────────────────────┬──────────────────────────┘
                                       │
            ┌──────────────────────────┴──────────────────────────┐
            ▼                                                     ▼
 ┌──────────────────────┐                              ┌──────────────────────┐
 │ Phase 5: Permissions │                              │ Phase 6: Comp Block  │
 │ Runtime & AppOps     │                              │ Receiver/Svc Rules   │
 └──────────────────────┘                              └──────────────────────┘
            │                                                     │
            └──────────────────────────┬──────────────────────────┘
                                       │
            ┌──────────────────────────┴──────────────────────────┐
            ▼                                                     ▼
 ┌──────────────────────┐                              ┌──────────────────────┐
 │ Phase 7: RunningApps │                              │ Phase 8: Usage Stats │
 │ Processes & Memory   │                              │ Storage & Timers     │
 └──────────────────────┘                              └──────────────────────┘
            │                                                     │
            └──────────────────────────┬──────────────────────────┘
                                       │
            ┌──────────────────────────┴──────────────────────────┐
            ▼                                                     ▼
 ┌──────────────────────┐                              ┌──────────────────────┐
 │ Phase 9: Debloat     │                              │ Phase 10: Macros     │
 │ Curated OEM Presets  │                              │ 1-Click Operations   │
 └──────────────────────┘                              └──────────────────────┘
```

---

### Phase 1: App Inspector (App Details Viewer)
> **Status:** Implemented 2026-11-23. Built as `com.sanctum.tower.ui.details.AppDetailsFragment` (+ `AppDetailsViewModel`, `AppDetailsModel`, `AppDetailsAdapters`). Accessible via row info button and context menu in `AppsFragment`. Uses 100% standard framework PackageManager APIs, Blue Archive Night glass UI with zero blur, zero INTERNET permission, offline.

- **User Value**:
  Transform Sanctum Tower from a binary freeze list into a deep inspection tool. Users can inspect any application's components (Activities, Services, Broadcast Receivers, Content Providers), signature certificate fingerprints, install/update timestamps, UID, process name, data paths, and manifest metadata.
- **Source Artifacts from AppManager**:
  - `io.github.muntashirakon.AppManager.details.AppDetailsActivity` *(TO VERIFY)*
  - `io.github.muntashirakon.AppManager.details.AppDetailsViewModel` *(TO VERIFY)*
  - Certificate / Signature parser: `CertUtils.java` / `SignatureUtils.java` *(TO VERIFY)*
  - Manifest XML reader / decompiled metadata extractor: `ApkParser.java` *(TO VERIFY)*
- **Sanctum Tower Integration**:
  - Target subpackage: `com.sanctum.tower.ui.details`.
  - UI Component: `AppDetailsFragment` hosted via `mobile_navigation.xml` (or full-screen dialog / sub-activity).
  - Navigation: Triggered by clicking an app item in `AppsFragment` (or tapping "App Details" from the context menu).
  - Primary Working Mode: **100% Standard Android PackageManager APIs**.
    - No Root or Shizuku required for standard inspection.
    - Component listings retrieved via `PackageManager.GET_ACTIVITIES | GET_SERVICES | GET_RECEIVERS | GET_PROVIDERS | GET_PERMISSIONS | GET_SIGNING_CERTIFICATES`.
  - Action Bar / Quick Actions: Embed existing freeze/unfreeze/uninstall controls directly into the details header by calling `AppManager.setAppFrozen()` and `AppManager.uninstallApp()`.
- **Pre-Implementation Decisions**:
  - Should tapping an app in `AppsFragment` navigate to App Details, or should tapping continue to toggle the freeze state while a long-press/icon tap navigates to Details? *(Recommendation: Keep item click for selection/freeze toggle, add a dedicated info icon or keep context menu "Details" mapping to the new in-app inspector).*
- **Effort**: Medium.
- **Key Risks**: High memory allocation if target apps declare hundreds of components. Mitigated by using a `RecyclerView` with `DiffUtil` and lazy tab loading.

---

### Phase 2: Split APK & App Bundle Backup (`apk`)
> **Status:** Implemented 2026-11-23. Built as `com.sanctum.tower.apk.ApkBackup`. Packages `base.apk`, all split APKs (`split_config.*.apk`), and `meta.json` at the zip root into a `.apks` bundle via SAF (`ActivityResultContracts.CreateDocument`). Triggerable from the Inspector 'Backup APK' button and the apps list context menu. Read-only, zero permissions, zero INTERNET, offline.
> **v1.2 fix round — Implemented 2026-11-23:** Fixed single-APK backups (`splitSourceDirs` empty -> raw `.apk` without zip/`meta.json`) vs split `.apks` backups using `"application/octet-stream"` SAF MIME so providers do not append `.zip`; added split badge on apps list rows and `"Split APKs: N"` badge in App Inspector; removed Settings Device Owner ADB/uninstall notice blocks; hardened first-launch/navigation crashes (`HiddenApiBypass` in `HailApp`, cached `privateFlags` reflection, `HShizuku.pingBinder` guards, fragment lifecycle/debounce fixes) and added offline local `CrashLogger` (`filesDir/crash_logs/`, max 10) with Settings viewer/copy/share/clear; added IO-thread installed-apps loading + label/Drawable/app-list caching in `AppsViewModel` and `AppIconCache`.

- **User Value**:
  Upgrades single-base-APK extraction into full support for modern App Bundles (Split APKs). Users can export `.apks` zip archives containing `base.apk` alongside all architecture/density/language split APKs, ensuring complete offline reinstallability.
- **Source Artifacts from AppManager**:
  - `io.github.muntashirakon.AppManager.apk.ApkUtils` *(TO VERIFY)*
  - Split APK collector logic (`ApplicationInfo.splitSourceDirs`)
  - Zip streaming engine for SAF output
- **Sanctum Tower Integration**:
  - Target subpackage: `com.sanctum.tower.apk`.
  - Replace `extractApk` in `AppsFragment.kt` with `ApkExporter.kt`.
  - Storage I/O: Uses Android Storage Access Framework (`ActivityResultContracts.CreateDocument`), outputting MIME type `application/vnd.android.package-archive` or `application/zip` for `.apks`.
  - Execution Model: Kotlin Coroutines with `Dispatchers.IO`. Streams APK slices via `ZipOutputStream` with chunked progress reporting.
  - Working Mode: Standard user-space file reading for user apps. If an app source is restricted, fallback to streaming via `HShizuku` or `HShell`.
- **Pre-Implementation Decisions**:
  - File extension preference: `.apks` vs `.zip`. *(Recommendation: `.apks` with standard zip compression).*
- **Effort**: Small to Medium.
- **Key Risks**: Large split packages (e.g. 2GB games) causing I/O timeouts. Add cancellation token support to the progress dialog.

---

### Phase 3: Batch Operations & Multi-Select (`batchops`)
> **Phase 3 — Implemented 2026-11-23:** Built idiomatic Kotlin batch engine under `com.sanctum.tower.ui.apps.batch` (`BatchActionType`, `BatchProgress`, `BatchResult`, `BatchOpsExecutor`) with configuration-retained selection state and `Mutex`/redraw-suspension race guards in `AppsViewModel`. Long-press enters multi-select mode in `AppsFragment` with a slide-up Blue Archive Night glass floating palette (`Select all`, `Invert`, `Clear/Exit`, `Freeze`, `Unfreeze`, `Uninstall` with confirmation dialog), routing Freeze/Unfreeze through `AppManager.setListFrozen()` and `HailData.workingMode`, and Uninstall through `AppManager.uninstallApp()`. `AppDetailsFragment` (via row info icon) remains the clean 1-tap path for App Inspector and Backup APK without long-press gesture conflicts.
> **Rotating Halo Loading — Implemented 2026-11-23:** Added `res/drawable/ic_halo_loading.xml` and `com.sanctum.tower.views.HaloLoadingView` (`ObjectAnimator` 360° linear rotation, lifecycle-safe attach/visibility/detach handling), replacing spinner `ProgressBar` widgets across App Inspector, progress dialogs, and initial apps list loading (preserving `dialog_backup_progress.xml` determinate bar).

- **User Value**:
  Empowers users to multi-select apps in `AppsFragment` and perform mass actions: Batch Freeze, Batch Unfreeze, Batch Force-Stop, Batch APK Export, and Batch Tag Assignment.
- **Source Artifacts from AppManager**:
  - `io.github.muntashirakon.AppManager.batchops.BatchOpsManager` *(TO VERIFY)*
  - Batch action queue & progress listener interfaces
- **Sanctum Tower Integration**:
  - Target subpackage: `com.sanctum.tower.ui.apps.batch`.
  - UI Component: Contextual Action Bar (CAB) or slide-up glass floating action palette in `AppsFragment`.
  - Execution Model: Seamlessly routes into Sanctum's existing `AppManager.setListFrozen()`.
  - Working Mode: Reuses existing `HailData.workingMode` (Shizuku, Root, Device Owner, Dhizuku).
- **Pre-Implementation Decisions**:
  - Selection gesture: Multi-check checkboxes vs long-press activation. *(Recommendation: Long-press activates multi-select mode with floating glass action bar).*
- **Effort**: Medium.
- **Key Risks**: UI race conditions during rapid state changes. Mitigate by using `DirtyDataUpdater.kt` and suspending list redraws until the batch run completes.

---

### Phase 4: Offline Tracker & Library Scanner (`scanner`)
> **Phase 4 — Implemented 2026-11-23:** Built 100% offline streaming DEX & native library scanner under `com.sanctum.tower.scanner` (`ScannerModels.kt`, `TrackerDatabase.kt`, `ApkScanner.kt`) backed by curated `app/src/main/assets/trackers.json` preloaded once at startup into a byte-Trie. Reads `ApplicationInfo.sourceDir` + `splitSourceDirs` directly on `Dispatchers.Default` with a reusable 64 KB sliding chunk buffer (128 MB per-DEX / 256 MB total / 60k-entry zip caps) and central-directory `.so`/ABI enumeration (`arm64-v8a`, `armeabi-v7a`, `x86_64`, etc.). Displayed in the new **Trackers & Libraries** tab in `AppDetailsFragment` using glass cards and zero blur.

- **User Value**:
  Privacy auditing without internet. Allows users to inspect apps for embedded third-party tracking/analytics SDKs (Google Firebase/AdMob, Facebook, Adjust, AppsFlyer, Unity Ads, etc.) and native architectures (`armeabi-v7a`, `arm64-v8a`, `x86_64`).
- **Source Artifacts from AppManager**:
  - Tracker signature database: `trackers.json` *(TO VERIFY location in AppManager)*
  - DEX string pattern scanner: `DexScanner.java` / `ClassScanner.java` *(TO VERIFY)*
  - Native library ELF analyzer: `NativeLibUtils.java` *(TO VERIFY)*
- **Sanctum Tower Integration**:
  - Target subpackage: `com.sanctum.tower.scanner`.
  - Database Storage: Static, pre-compiled JSON placed in `app/src/main/assets/trackers.json` (compressed via gzip if >200KB).
  - Privacy Architecture: **100% Offline.** Zero remote signature fetching.
  - UI Placement: Dedicated "Trackers & Libraries" tab in `AppDetailsFragment`.
  - Execution Model: Asynchronous DEX parsing in `Dispatchers.Default` using streaming bytes (never loading entire DEX files into heap).
- **Pre-Implementation Decisions**:
  - Signature update mechanism: Bundled statically per app release vs manual offline JSON file import. *(Recommendation: Bundled statically in APK assets; updated only on app release).*
- **Effort**: Medium.
- **Key Risks**: Low-end devices running out of memory scanning large 100MB DEX files. Mitigate by scanning zip entry header names and DEX string tables with strict memory limits.

---

### Phase 5: Permission & App Ops Manager (`permission`)
> **Phase 5 — Implemented 2026-11-23:** Built Permission & App Ops Manager under `com.sanctum.tower.permission` (`PermissionModels.kt`, `AppOpsCatalog.kt`, `AppOpEntryExtractor.kt`, `PermissionManager.kt`), extending `HPackages.setAppOpMode`, `HShizuku` (`IAppOpsService` + `IPermissionManager`/`IPackageManager` with `pm` & `appops` CLI fallbacks), `HShell` (`pm grant/revoke`, `appops get/set`), and `HPolicy` (`DevicePolicyManager.setPermissionGrantState`).
> **Phase 5 Optimization — Implemented 2026-11-23:** Split into three non-overlapping App Inspector tabs: **Permissions** (declared permissions with `INTERNAL`/`EXTERNAL` scope badge, `Group`, protection tokens, optional description), **Uses permissions** (manifest requested permissions with full protection/flag tokens, defining `Package`, runtime toggle switches, dangerous-permission confirmation, read-only glass banner), and **App ops** (`0..153` Android API 23–36 catalog + runtime `AppOpsManager._NUM_OP`/`opToName` discovery, prominent op number tile, mode + Duration + Accept time metadata, sensitive op confirmation dialog); added API 31+ `scrollCaptureHint` exclusion of fixed chrome in `MainActivity` and `AppDetailsFragment` (including `detailsRecyclerView` only) to prevent long-screenshot duplication.
> **v1.8 (Phase 5 Optimization) — Implemented 2026-11-23:** Added Java `com.sanctum.tower.permission.AppOpsCompat` mirroring `AppOpsManagerCompat` reflection (`permissionToOpCode`, `strOpToOp`, `opToSwitch`, `opToDefaultMode`, `opToPermission`, `getOpsForPackage`); added live search bar (`@id/details_search_bar`) filtering the active App Inspector tab (confirming main Apps list already provides `SearchView` + Fuzzy/NineKey/Pinyin search); expanded `Permissions` tab (`extractDeclaredPermissions`) to collect component-required permissions across activities, services, providers (`readPermission` + `writePermission`), and receivers as deduped `EXTERNAL` entries sorted after `INTERNAL` entries; upgraded `Uses permissions` toggles via `permissionToOpCode` so AppOp-backed special permissions (`SYSTEM_ALERT_WINDOW`, `WRITE_SETTINGS`, etc.) toggle `ALLOWED <-> IGNORED` via `setAppOpMode` alongside `pm grant/revoke` runtime permissions, disabling non-toggleable entries and always showing the glass warning banner when unprivileged; added one-tap `ALLOWED <-> IGNORED` `MaterialSwitch` + in-place `DiffUtil` refresh on every App Ops row with 4-mode row-tap dialog (`Allow`/`Ignore`/`Deny`/`Default` showing op number, name, description); bumped `versionName = "1.8"` / `versionCode = 9`.
- **User Value**:
  Fine-grained control over permissions and background behaviors. Inspect granted/revoked permissions and toggle AppOps flags (e.g. `RUN_IN_BACKGROUND`, `SYSTEM_ALERT_WINDOW`, `VIBRATE`, `ACCESS_RESTRICTED_SETTINGS`).
- **Source Artifacts from AppManager**:
  - `io.github.muntashirakon.AppManager.permission.PermissionManager` *(TO VERIFY)*
  - AppOps definitions table: `AppOpsUtils.java` *(TO VERIFY)*
- **Sanctum Tower Integration**:
  - Target subpackage: `com.sanctum.tower.permission`.
  - UI Component: "Permissions & AppOps" tab in `AppDetailsFragment`.
  - Working Mode:
    - Standard viewing: Standard `PackageManager`.
    - Toggling runtime permissions: `HShizuku` (`IPackageManager.grantRuntimePermission`) or `HShell` (`pm grant / revoke`).
    - Toggling AppOps: Extend existing `HPackages.setAppRestricted()` and `HShizuku` (`IAppOpsService.setMode`).
    - Device Owner: `HPolicy` (`DevicePolicyManager.setPermissionGrantState`).
- **Pre-Implementation Decisions**:
  - Read-only vs Read-Write in unprivileged mode: In unprivileged mode, show permission states as read-only; display a glass warning badge when Shizuku/Root is required to toggle.
- **Effort**: Medium.
- **Key Risks**: Toggling critical permissions can cause target app crashes. Must include confirmation dialogs for dangerous permissions.

---

### Phase 6: Component Blocking & Rules (`rules`)
> **Status:** Implemented 2026-11-23 (`v1.10`, `versionCode = 11`). Built hybrid Java core engine (`com.sanctum.tower.rules`: `ComponentRule`, `RulesBackend`, `ComponentUtils`, `RulesRepository`, `ComponentsBlocker`) + Kotlin bridges & UI (`RulesController`, `BootRulesWorker`, `BootCompletedReceiver`, Inspector **Rules** tab & component toggles/method dialogs, global `RulesFragment` / `nav_rules`, and Settings category). Silent-success / failure-only-toast discipline enforced across all rule mutations and resets.
> **v1.13 Fix — Implemented 2026-11-24:** Fixed failed-rule persistence bug (`applySingleComponentRule` + `applyRules` now execute PM/IFW and verify live read-back *before* touching `ruleMap` or TSV storage, reverting switches cleanly via `OnCheckedChangeListener` on failure); added per-rule Trash Delete (`btn_rule_delete` -> `deleteSingleRule`) in both Inspector **Rules** tab and grouped global `RulesFragment` / `RulesAdapter`; added upfront backend `canModifyComponentType` capability checks disabling non-root `ACTIVITY` toggles with `"Requires root"` (`@string/rule_requires_root`) instead of allowing fail-on-tap.
> **v1.14 Extension — Implemented 2026-11-24:** Extended `RulesPrivilege.canModifyType` (`RulesBackend.canModifyComponentType`) from `ACTIVITY`-only to all four component types (`ACTIVITY`, `RECEIVER`, `SERVICE`, and `PROVIDER`), so non-root tiers show the same disabled toggle and red `"Requires root"` (`@string/rule_requires_root`) label upfront across **Activities**, **Receivers**, **Services**, **Providers**, the **Rules** tab, and global `RulesFragment`.

- **User Value**:
  Surgical component-level neutering of Activities, Broadcast Receivers, Services, and Content Providers without freezing the entire application. Users can silence background ad/tracker receivers, analytics services, or unwanted entrypoints while keeping the app unfrozen and usable, with persisted rules that survive reboots and a one-tap recovery path.

- **Source Artifacts from AppManager v4.1.1 (`Guralt/AppManager`)**:
  - `app/src/main/java/io/github/muntashirakon/AppManager/rules/compontents/ComponentsBlocker.java` (612 lines): Per-package rule store (`getInstance(packageName, userHandle)` / `getMutableInstance(packageName, userHandle)`), component mutators (`addComponent`, `removeComponent`, `deleteComponent`, `isComponentBlocked`), rule application (`applyRules()`, `applyAllRules()`), and `SYSTEM_RULES_PATH` pointing to `/data/system/ifw`.
  - `app/src/main/java/io/github/muntashirakon/AppManager/rules/struct/ComponentRule.java`: Per-component state model encoding active vs pending transition statuses — PM disabled (`dis_true`), IFW blocked (`ifw_true`), forced enabled (`en_true`), default/unblocked (`unblocked`), plus pending "to be" states (`dis_false`, `ifw_false`, `en_false`) tracked prior to commit/apply.
  - `app/src/main/java/io/github/muntashirakon/AppManager/rules/compontents/ComponentUtils.java`: `getIFWRulesForPackage(packageName)` parsing active Intent Firewall XML rule files from `/data/system/ifw/<packageName>.xml` and verifying live blocked state alongside `PackageManager`.

- **Sanctum Tower Integration (`com.sanctum.tower.rules`)**:
  - **Language Strategy** (matching v1.8's `AppOpsCompat.java` + Kotlin UI split):
    - **Java** (`app/src/main/java/com/sanctum/tower/rules/`): Core rules engine, state machine, rule persistence, and IFW XML serializer/parser (`ComponentRule`, `RulesBackend`, `ComponentsBlocker`, `ComponentUtils`, `RulesRepository`).
    - **Kotlin** (`app/src/main/kotlin/com/sanctum/tower/...`): Privilege bridges in `HShizuku` / `HShell` / `HPackages`, `RulesController`, `BootRulesWorker` / `BootCompletedReceiver`, ViewModels (`AppDetailsViewModel`, `RulesViewModel`), adapters (`ComponentAdapter`, `AppRulesAdapter`, `RulesAdapter`), and Blue Archive Night glass UI (`RulesFragment`, `AppDetailsFragment`, `SettingsFragment`).
  - **Rule Model & Persistence (`ComponentRule` + `ComponentsBlocker`)**:
    - Per-package rule store keyed by `(packageName, userId)` via `ComponentsBlocker.getInstance(context, pkg, userId)` / `getMutableInstance(context, pkg, userId)`.
    - Supported component types: `ACTIVITY`, `RECEIVER`, `SERVICE`, `PROVIDER` (Android IFW only intercepts `ACTIVITY`, `RECEIVER`, and `SERVICE`; `PROVIDER` blocking uses Tier 1 PM only).
    - Statuses matching AppManager's `ComponentRule`:
      - Committed active states: `"dis_true"` (PM `COMPONENT_ENABLED_STATE_DISABLED`), `"ifw_true"` (IFW `<component-filter>` rule active in `/data/system/ifw`), `"en_true"` (PM `COMPONENT_ENABLED_STATE_ENABLED`), `"unblocked"` (default state; rule entry cleaned up on apply).
      - Pending "to be" states before/during commit: `"dis_false"`, `"ifw_false"`, `"en_false"`.
    - Offline persistence in app-private storage (`filesDir/rules/u<userId>/<packageName>.tsv`, atomic temp-file + rename writes) so rules survive reboots and app updates, allowing `applyAllRules()` re-application on demand or after reboot when enabled.
  - **Privilege Tiers**:
    - **Tier 1 — PackageManager Component Toggles (Base: Shizuku / Root / Priv-App)**:
      - Disables/enables/resets individual components via `PackageManager.setComponentEnabledSetting` (`COMPONENT_ENABLED_STATE_DISABLED` with `DISABLED_USER` non-root fallback) using `DONT_KILL_APP`.
      - `HShizuku`: `IPackageManager.setComponentEnabledSetting` with `pm` shell fallback (`'$pkg/$cls'`).
      - `HShell`: `pm disable --user <uid> '$pkg/$cls'`, `pm enable`, `pm default-state`.
      - Live read-back via standard `PackageManager.getComponentEnabledSetting(ComponentName)` in `HPackages` (with `MATCH_DISABLED_COMPONENTS` in `AppDetailsViewModel` so PM-disabled components remain visible).
    - **Tier 2 — Full Intent Firewall (`IFW`, Root Only)**:
      - Reads and writes `/data/system/ifw/<packageName>.xml` (`SYSTEM_RULES_DIR = "/data/system/ifw"`) via `HShell` or root `HShizuku` using validated identifiers (`Regex`), single-quoted paths, `chmod 0644`, `chown root:root`, and atomic `mv -f`.
      - Generates standard Android IFW `<rules>` XML grouping blocked entries under `<activity block="true" log="false">`, `<broadcast block="true" log="false">`, and `<service block="true" log="false">` with `<component-filter name="<pkg>/<cls>" />`; deletes `/data/system/ifw/<packageName>.xml` when no IFW rules remain.
      - `ComponentUtils.getIFWRulesForPackage(packageName, backend)` parses `/data/system/ifw/<packageName>.xml` via `XmlPullParser` for read-back verification.
  - **UI & Inspector Integration (Blue Archive Night Glass, Zero Blur)**:
    - **App Inspector Tabs (`Activities`, `Receivers`, `Services`, `Providers`, `Rules`)**:
      - Each `item_detail_component.xml` row shows rule status badges (`IFW Blocked`, `PM Disabled`, `PM + IFW`, `Forced Enabled`, `Enabled`) and a trailing `MaterialSwitch`, while row tap opens a method/state choice dialog (`Default`, `IFW` when root, `PM Disable`, `Force Enabled`).
      - New **Rules** tab (`AppRulesAdapter`) lists all active/saved rules for the package with live search, toggle switches, method dialog, `Re-apply Rules`, and `Reset All Components`.
      - Header **Reset All Components** button provides unconditional one-tap recovery even if the target app crashes on launch.
    - **Global Rules View (`RulesFragment` / `nav_rules`)**:
      - Opened from **SettingsFragment** ("Blocked Components & Rules"). Lists every package with saved TSV or live IFW rules, summary counts, live search, `Re-apply All`, per-app `Reset`, and tap-to-inspect navigation.
  - **Settled Design Decisions (Sensei)**:
    1. **Default blocking method**: Root defaults to **Intent Firewall (IFW)** for `ACTIVITY`/`RECEIVER`/`SERVICE` (`PROVIDER` always uses Tier 1 PM Disable); non-root privileged modes use **Tier 1 PM Disable**, with row-tap method selection when Root is active.
    2. **Rules screen placement**: Dedicated **`Rules`** tab inside App Inspector (`AppDetailsFragment`) PLUS a **`Blocked Components & Rules`** entry in `SettingsFragment` opening `RulesFragment` (`nav_rules`).
    3. **`BOOT_COMPLETED` auto-reapply**: Opt-in toggle (`HailData.AUTO_REAPPLY_RULES`, **default OFF**) in `SettingsFragment`; when enabled, `BootCompletedReceiver` enqueues `BootRulesWorker` to call `RulesController.reapplyAllRules()`.
- **Implemented File List (Phase 6)**:
  - **Java (`app/src/main/java/com/sanctum/tower/rules/`)**: `ComponentRule.java`, `RulesBackend.java`, `ComponentUtils.java`, `RulesRepository.java`, `ComponentsBlocker.java`.
  - **Kotlin Core & Workers (`app/src/main/kotlin/com/sanctum/tower/`)**: `rules/RulesController.kt`, `work/BootRulesWorker.kt`, `receiver/BootCompletedReceiver.kt`, `app/HailData.kt`, `utils/HShizuku.kt`, `utils/HShell.kt`, `utils/HPackages.kt`.
  - **Kotlin UI & ViewModels**: `ui/details/AppDetailsModel.kt`, `ui/details/AppDetailsViewModel.kt`, `ui/details/AppDetailsAdapters.kt`, `ui/details/AppDetailsFragment.kt`, `ui/rules/RulesViewModel.kt`, `ui/rules/RulesAdapter.kt`, `ui/rules/RulesFragment.kt`, `ui/settings/SettingsFragment.kt`.
  - **Manifest, Layouts, Navigation & Strings (`app/src/main/`)**: `AndroidManifest.xml`, `res/navigation/mobile_navigation.xml`, `res/values/strings.xml`, `res/layout/fragment_app_details.xml`, `res/layout/item_detail_component.xml`, `res/layout/item_detail_rules_header.xml`, `res/layout/item_detail_rule_entry.xml`, `res/layout/fragment_rules.xml`, `res/layout/item_global_rule.xml`.

---

### Phase 7: Running Apps & Process Monitor (`runningapps`)
> **Status:** Implemented 2026-11-24 (`v1.11`, `versionCode = 12`). Built hybrid Java process engine (`com.sanctum.tower.running`: `ProcFs`, `ProcessItem`, `AppProcessItem`, `ProcessBackend`, `ProcessParser`) + Kotlin bridges & UI (`RunningViewModel`, `RunningAdapter`, `RunningFragment` at `nav_running` reachable from `AppsFragment` toolbar). Manual pull-to-refresh + toolbar Refresh button only (zero periodic WorkManager or polling service), Blue Archive Night glass cards (zero blur), and silent-success / failure-only-toast actions (Inspect, Force stop, Freeze/Unfreeze).

- **User Value**:
  View real-time running processes, thread counts, memory footprints (PSS/RSS) alongside a `/proc/meminfo` device memory header, filter by installed apps / user apps / live search, and immediately inspect, force-stop, or freeze/unfreeze background tasks.
- **Source Artifacts from AppManager v4.1.1 (`Guralt/AppManager`)**:
  - `RunningAppsViewModel.java`, `ProcessParser.java`, `ProcessItem.java`, `AppProcessItem.java`, `ProcFs`, `RunningAppsAdapter.java`, `RunningAppsActivity.java`.
- **Sanctum Tower Integration**:
  - **Java (`app/src/main/java/com/sanctum/tower/running/`)**: `ProcFs.java`, `ProcessItem.java`, `AppProcessItem.java`, `ProcessBackend.java`, `ProcessParser.java`.
  - **Kotlin (`app/src/main/kotlin/com/sanctum/tower/`)**: `ui/running/RunningViewModel.kt`, `ui/running/RunningAdapter.kt`, `ui/running/RunningFragment.kt`, `ui/apps/AppsFragment.kt`, `app/AppManager.kt` (`forceStopApp`), `utils/HShizuku.kt`, `utils/HShell.kt`.
  - **Layouts, Menus, Navigation & Strings (`app/src/main/res/`)**: `layout/fragment_running.xml`, `layout/item_running_app.xml`, `layout/item_running_process_line.xml`, `menu/menu_running.xml`, `menu/menu_apps.xml`, `navigation/mobile_navigation.xml` (`nav_running`), `drawable/ic_outline_memory.xml`, `drawable/ic_outline_refresh.xml`, `drawable/ic_outline_more_vert.xml`, `values/strings.xml`.
  - **Working Mode**:
    - `HShizuku` (`IActivityManager.getRunningAppProcesses`, chunked 50-PID `getProcessMemoryInfo`, `executePs`) and `HShell` (`executePs`) with `ProcFs.parseProcDir` + `ActivityManager.getRunningAppProcesses` fallback, read-only warning banner (`item_detail_permission_warning`), and zero shell calls when unprivileged.
  - **Execution Model**: Manual `SwipeRefreshLayout` pull-to-refresh (synced with `HaloLoadingView`) + toolbar Refresh button only (no WorkManager or polling loop).

---

### Phase 8: App & Storage Usage Statistics (`usage`)
> **Status:** Implemented 2026-11-24 (`v1.12`, `versionCode = 13`). Built hybrid Java usage/storage engine (`com.sanctum.tower.usage`: `TimeInterval`, `UsageStatsManagerCompat`, `AppStorageStats`, `StorageStatsHelper`, `PackageUsageInfo`, `AppUsageStatsManager`) + Kotlin UI (`UsageFormatters`, `UsageViewModel`, `UsageAdapter`, `UsageFragment` at `nav_usage` reachable from `AppsFragment` toolbar, plus dedicated **Usage** tab in `AppDetailsFragment`). 100% standard Android framework APIs (`StorageStatsManager`, `UsageStatsManager`, `AppOpsManager`) with legacy/permissionless file-stat storage fallback and Blue Archive Night glass cards (zero blur).

- **User Value**:
  Detailed breakdown of storage (APK/Code, App Data, Cache) with segmented storage bar and foreground usage time, launch count, and last-used timestamps across Daily, Weekly, and Total intervals—both per-app inside the Inspector and across all installed apps globally.
- **Source Artifacts from AppManager v4.1.1 (`Guralt/AppManager`)**:
  - `usage/AppUsageStatsManager.java`, `compat/UsageStatsManagerCompat.java`, `usage/PackageUsageInfo.java`, `usage/TimeInterval.java`.
- **Sanctum Tower Integration**:
  - **Java (`app/src/main/java/com/sanctum/tower/usage/`)**: `TimeInterval.java`, `UsageStatsManagerCompat.java`, `AppStorageStats.java`, `StorageStatsHelper.java`, `PackageUsageInfo.java`, `AppUsageStatsManager.java`.
  - **Kotlin (`app/src/main/kotlin/com/sanctum/tower/`)**: `ui/usage/UsageFormatters.kt`, `ui/usage/UsageViewModel.kt`, `ui/usage/UsageAdapter.kt`, `ui/usage/UsageFragment.kt`, `ui/details/AppDetailsModel.kt`, `ui/details/AppDetailsViewModel.kt`, `ui/details/AppDetailsAdapters.kt` (`AppUsageAdapter`), `ui/details/AppDetailsFragment.kt` (`TAB_USAGE`), `ui/apps/AppsFragment.kt`.
  - **Layouts, Menus, Navigation & Strings (`app/src/main/res/`)**: `layout/fragment_usage.xml`, `layout/item_usage_app.xml`, `layout/item_detail_usage_storage.xml`, `layout/item_detail_usage_stats.xml`, `menu/menu_usage.xml`, `menu/menu_apps.xml`, `navigation/mobile_navigation.xml` (`nav_usage`), `drawable/ic_outline_bar_chart.xml`, `values/strings.xml`.
  - **Framework APIs & Fallbacks**:
    - Storage: `StorageStatsManager.queryStatsForPackage()` (API 26+, subtracting `cacheBytes` from raw `dataBytes` to prevent double counting), catching `SecurityException` and falling back to file-stat measurement (`sourceDir`, split APKs, `nativeLibraryDir`, readable `dataDir`/`Android/data/<pkg>`). Storage breakdown remains available even without Usage Access.
    - Usage: `UsageStatsManagerCompat.queryEventsSorted` + `UsageStatsManager.queryUsageStats` aggregates (uses `android.permission.PACKAGE_USAGE_STATS` already declared in `AndroidManifest.xml`).
  - **Working Mode**: **100% Standard Android Framework APIs**. Zero root, zero Shizuku, zero network stats, zero app-standby calls.
- **Pre-Implementation Decisions**:
  - Missing Usage Access: Shows an in-app Blue Archive Night glass dialog with **Open Settings** (`Settings.ACTION_USAGE_ACCESS_SETTINGS`) and **Dismiss**, plus inline warning banner (`usage_permission_banner`), refreshing automatically in `onResume()` when returning from Settings.
- **Effort**: Small to Medium.
- **Key Risks**: Storage calculation on API 23–25 or without Usage Access relies on readable file-stat fallback (`isApproximate`).

---

### Phase 9: Debloat Catalog (`debloat`)
> **Status:** Implemented 2026-11-24 (`v1.13`, `versionCode = 14`). Bundled AppManager v4.1.1's offline `assets/debloat.json` (`1,063,205` bytes, 4,801 entries) and `assets/suggestions.json` (`7,637` bytes) under `com.sanctum.tower.debloat` (`SuggestionObject`, `DebloatObject`, `DebloatCatalogLoader` via `android.util.JsonReader` — zero Gson, zero external links/URLs) and Kotlin UI (`DebloatViewModel`, `DebloatAdapter`, `DebloatFragment` at `nav_debloat` reachable from `AppsFragment` toolbar). Matches installed packages against `Build.MANUFACTURER` (with OEM selector), filters by **All / Safe / Caution / Dangerous**, shows replacement suggestions (`label` + `reason`), enforces strict **Freeze-only** (`AppManager.setListFrozen(true, ...)` + `AppsViewModel.invalidateCache(clearLabels = false)`) with one-tap per-row **Freeze** + **Freeze all Safe** and mandatory confirmation dialogs for **Caution** and **Dangerous** (checkbox-gated) packages.

- **User Value**:
  Curated, community-verified OEM lists (Samsung, Xiaomi, Google Pixel, BBK/Oppo/Vivo, Huawei, and more) categorizing installed packages as Safe, Caution, or Dangerous to freeze.
- **Source Artifacts from AppManager v4.1.1 (`Guralt/AppManager`)**:
  - Bundled JSON catalogs: `app/src/main/assets/debloat.json` (`1,063,205` bytes) + `app/src/main/assets/suggestions.json` (`7,637` bytes).
  - Catalog models & loader: `DebloatObject.java`, `SuggestionObject.java`, `DebloaterViewModel.java` (`DebloatCatalogLoader.java`).
- **Sanctum Tower Integration**:
  - **Java (`app/src/main/java/com/sanctum/tower/debloat/`)**: `SuggestionObject.java`, `DebloatObject.java`, `DebloatCatalogLoader.java`.
  - **Kotlin (`app/src/main/kotlin/com/sanctum/tower/ui/debloat/`)**: `DebloatViewModel.kt`, `DebloatAdapter.kt`, `DebloatFragment.kt`, plus `ui/apps/AppsFragment.kt` (`action_debloat` -> `nav_debloat`).
  - **Layouts, Menu, Navigation, Colors & Strings (`app/src/main/res/`)**: `layout/fragment_debloat.xml`, `layout/item_debloat_app.xml`, `layout/dialog_debloat_dangerous.xml`, `menu/menu_debloat.xml`, `menu/menu_apps.xml`, `navigation/mobile_navigation.xml` (`nav_debloat`), `drawable/ic_outline_cleaning.xml`, `values/colors.xml`, `values/strings.xml`.
- **Pre-Implementation Decisions**:
  - Scope of action: **Freeze only** via `AppManager.setListFrozen(true, ...)` — zero uninstall/reinstall UI or actions.
- **Effort**: Small.
- **Key Risks**: Users freezing critical system components. Strict Caution confirmation dialog and checkbox-gated Dangerous warning dialog enforced.

---

### Phase 10: One-Click Operations (`oneclickops`)
> **Status:** Implemented 2026-11-24 (`v1.14`, `versionCode = 15`) — **Final Phase Complete (All 10 Phases Implemented)**. Also added the **Inspector Uninstall** button (`btn_uninstall` + `uninstall_unavailable_reason`) in `AppDetailsFragment` / `AppDetailsViewModel` with confirmation dialog, `BuildConfig.APPLICATION_ID` self-guard, system-app mode gating, silent completion + cache invalidation (`navigateUp()`), and `SYSTEM_DIALOG_LAUNCHED` resume verification.

- **User Value**:
  Automated macro shortcuts: **Trim Caches for All Apps**, **Freeze All Non-Whitelisted Apps**, and **Force Stop All Background User Apps**, paired with a unified live-searchable Whitelist Editor synced with Home/API/`AutoFreezeWorker`.
- **Source Artifacts from AppManager v4.1.1 (`Guralt/AppManager`)**:
  - `OneClickOpsActivity.java`, `OneClickOpsViewModel.java`, `BatchOpsManager.java` (`OP_CLEAR_CACHE`).
- **Sanctum Tower Integration**:
  - **Java Engine (`app/src/main/java/com/sanctum/tower/oneclick/`)**: `OneClickMacroType.java`, `OneClickCandidate.java`, `OneClickPlan.java`, `OneClickResult.java`, `OneClickExclusionPolicy.java`.
  - **Core Utilities**: `HShizuku.clearAppCache`, `HShell.clearAppCache`, `AppManager.clearAppCache`, and unified whitelist helpers in `HailData` (`ONE_CLICK_WHITELIST`, `getWhitelistedPackages`, `isWhitelisted`, `setWhitelisted`) shared by `PagerFragment`, `ApiActivity`, and `AutoFreezeWorker`.
  - **Kotlin UI (`app/src/main/kotlin/com/sanctum/tower/ui/oneclick/`)**: `OneClickViewModel.kt`, `OneClickAdapter.kt`, `OneClickFragment.kt` (`nav_one_click`, launched via `action_one_click` in `AppsFragment`).
  - **Layouts, Menu, Navigation & Resources (`app/src/main/res/`)**: `layout/fragment_one_click.xml`, `layout/item_one_click_header.xml`, `layout/item_one_click_macro.xml`, `layout/item_one_click_whitelist_header.xml`, `layout/item_one_click_whitelist.xml`, `menu/menu_one_click.xml`, `menu/menu_apps.xml`, `navigation/mobile_navigation.xml` (`nav_one_click`), `drawable/ic_outline_bolt.xml`, `values/strings.xml`.
- **Pre-Implementation Decisions**:
  - Whitelist enforcement & safety exclusions: `OneClickExclusionPolicy` strictly excludes Sanctum Tower (`BuildConfig.APPLICATION_ID`), the unified user whitelist, persistent/critical packages (including active launcher, SMS, dialer, IME, accessibility, and device admin packages), and active foreground/FGS packages; Force Stop operates strictly on user apps even when "Include system apps" is toggled on; unsupported working modes disable affected macros upfront with an explicit reason and abort safely with a compact result summary (`succeeded` / `failed` / `skipped`) instead of success toasts.
- **Effort**: Small.
- **Key Risks**: Accidental disruption of foreground music or navigation apps without proper whitelist checks — mitigated via `UsageStatsManager` + `RunningAppProcessInfo` foreground detection and confirmation dialogs showing exact target and exclusion counts.

---

### v1.15 Update — Inspector Action Grid & Smart-AutoClicker Integration (`com.sanctum.tower.autoclick`)
- **Part A — Inspector Button Grid (`fragment_app_details.xml`)**: Placed `btn_uninstall` and `btn_reset_components` in a balanced 2-column horizontal row matching the Freeze/Launch and Backup APK/App info rows above (`38dp` height, `18dp` icons, equal weights, destructive `md_theme_error` tint, with `uninstall_unavailable_reason` below row 3).
- **Part B — Auto Clicker Replacing One-Click Freeze Macro Card**:
  - Replaced the `"Freeze All Non-Whitelisted Apps"` macro card on the One-Click Operations screen (`OneClickFragment` / `OneClickAdapter`) with the `"Auto Clicker"` card opening `nav_auto_click`.
  - **Preserved Phase 10 Core & API**: `Trim Caches`, `Force Stop All Background User Apps`, `Include system apps`, the Whitelist Editor, and `${applicationId}.action.FREEZE_NON_WHITELISTED` (`ApiActivity` / `HailApi` / `AutoFreezeService` / `QSTileService`) remain 100% operational.
  - **Full Offline Smart-AutoClicker (Klick'r) Architecture**:
    - **Regular Mode (`RegularConfigFragment`)**: Repeated Click / Swipe / Pause sequences, interactive on-screen coordinate/swipe picking, press/swipe durations, step intervals, repeat counts (`0` = infinite), max duration minutes, and randomization.
    - **Smart Mode (`SmartConfigFragment`, `SmartEventFragment`, `ScenarioEngine`)**: Priority-sorted events with `AND`/`OR` matching across Image detection (`BitmapTemplateMatcher` pure-Android coarse-to-fine ZNCC + RGB check, `WHOLE_SCREEN`/`IN_AREA`/`EXACT` regions, 50–99% threshold), Timer triggers, Counter checks, and dynamic `BroadcastReceiver` triggers; executing Clicks (matched template center or fixed), Swipes, Pauses, Counter operations, Event flow control (enable/disable/toggle/stop), and Android Intents (broadcast/activity).
    - **Management & System Integration**: Scenario list CRUD + SAF `.zip`/`.json` offline backup import/export (`AutoClickBackupManager`), `AutoClickAccessibilityService` (`dispatchGesture`), `AutoClickForegroundService` (`specialUse|mediaProjection` with Android 14+ MediaProjection FGS compliance), `AutoClickFloatingOverlay` + `OverlayPickerCanvasView`, `AutoClickQSTileService`, and `AutoClickPermissionDialog` with plain-text GPL-3.0 attribution to Smart-AutoClicker (Klick'r) in About (`msg_gpl_notice` & `res/raw/licenses`).

### v1.16 Update — Faithful Smart-AutoClicker Pointer Picking & Gesture Execution (`com.sanctum.tower.autoclick`)
- **Two-Window `OverlayMenu` Picking Architecture (`AutoClickFloatingOverlay`, `overlay_autoclick_picker.xml`, `overlay_autoclick_picker_menu.xml`)**:
  - Split full-screen canvas/HUD (`Window 1`, `FLAG_NOT_FOCUSABLE | FLAG_WATCH_OUTSIDE_TOUCH | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS` + cutout `SHORT_EDGES`) from a separate draggable floating control pill (`Window 2`) persisted per orientation in `autoclick_prefs`, adding an **Overlay Visibility** toggle (`btn_picker_hide`) to freely navigate underlying apps, disabled-until-valid Confirm feedback, and auto-hiding 3s top cutout-safe instruction banner.
- **Faithful Pickers & Pixel-Grid Magnifier (`ClickPickerView`, `ZoomedImageView`, `SwipeGesturePickerView`, `GestureRecorder`, `AreaCapturePickerView`)**:
  - **Point Picking (`ClickPickerView` + `ZoomedImageView`)**: Instant tap-to-place & 1:1 drag positioning (`28dp` pulsing `#5CC8FF` outer halo ring, `6dp` thickness, `3dp` inner dot, `1.75x` radial glow), zero dark fullscreen scrim, toggleable `1px/5px` fine-tune D-pad bar (auto-flipped top/bottom away from pointer), plus Smart-AutoClicker's `ZoomedImageView` (`ZOOM_FACTOR = 0.1f` nearest-neighbor pixel grid + tap-to-snap) whenever a MediaProjection frame is available.
  - **Swipe Picking & Recording (`SwipeGesturePickerView` + `GestureRecorder`)**: Drag Start (`S`), optional intermediate waypoints, and End (`E`) markers (`48dp` touch slop) with animated traveler dot over `swipeDurationMs`, or draw live inside `10dp/60dp` recording brackets with jitter filtering (`10dp`), angle lock (`16dp` / `0.9848` cos threshold), wait detection (`>=200ms`), and real duration capture stored in optional `GestureMotionPoint` waypoints.
  - **Area & Two-Phase Template Capture (`AreaCapturePickerView`)**: Outside-only `EVEN_ODD` scrim, 4 edge resize handles + center move; two-phase `SELECTION -> CAPTURE -> ADJUST` flow lets the user browse to the target screen, capture a frozen frame, pinch-zoom (`0.8x..3.0x`) / pan, and inverse-map the exact bitmap pixel crop.
- **Gesture Builder & Executor (`AndroidGestureBuilder`, `GestureExecutor`, `ScenarioEngine`, `AutoClickAccessibilityService`)**:
  - Ported `1..59_999ms` stroke bounds, API 26+ `StrokeDescription.continueWith` multi-segment/wait chaining with API 24-25 single-stroke fallback, Smart-AutoClicker `±5 px` / `±5 ms` single-pass randomization, and `CompletableDeferred` + timeout + `RuntimeException` protection on Main-thread gesture dispatch.

### v1.17 Update — Overlay Launch Fix, Vivo/OPPO OEM Gate & Klick'r-Faithful Simple Toolbar (`com.sanctum.tower.autoclick`)
- **Diagnostic Instrumentation (`AutoClickLog`)**:
  - Added tagged `AutoClick` logging across scenario list taps, permission gates, QS tile launches, repository load/lookup/decode paths, `AutoClickForegroundService` lifecycle, and `AutoClickFloatingOverlay` window attachment.
- **Overlay Attachment Fix & Vivo/OPPO OEM Gate (`AutoClickPermissions`, `AutoClickFloatingOverlay`, `AutoClickForegroundService`, `AutoClickPermissionDialog`)**:
  - Added `OverlayAttachCheck` (`checkOverlayAttachable`) checking `Settings.canDrawOverlays`, `AppOpsManager` `OPSTR_SYSTEM_ALERT_WINDOW`, and Vivo `float_window_apps` settings provider before attaching `TYPE_APPLICATION_OVERLAY` windows.
  - Wrapped all overlay and picker views in `ContextThemeWrapper(context, R.style.Theme_SanctumTower)`, converted `showControls()` to return `Boolean` with explicit exception logging, and updated `AutoClickForegroundService` to show a Toast, cleanly stop the foreground service, and deep-link OEM floating-window permission settings when attachment fails or a scenario is missing.
  - Added `btn_grant_oem_float` and OEM blocked status to `dialog_autoclick_permissions.xml` / `AutoClickPermissionDialog.kt`.
- **Simple-Mode (`ScenarioMode.REGULAR`) 5-Button Vertical Toolbar Rebuild (`SimpleOverlayController`, `DumbStepBriefView`, `GestureRecorder`)**:
  - Rebuilt the Simple overlay into Klick'r's compact 5-button vertical **Main Toolbar** (`Play/Pause` morphing vector with running-mode collapse of items 2–4 and 0-step `0.38f` disable, `Stop`, `Show Actions`, `Settings`, `Move`) and 5-button vertical **Actions Submenu** (`Back`, `Record`, `Add +`, `Hide Overlay` visibility toggle, `Move`), styled in Blue Archive Night glass (`bg_glass_toolbar` / `bg_glass_dialog`, `#F2111E36`, `1dp` `#807AD7FF` border, `#5CC8FF` accent, strictly zero blur) while preserving `ScenarioMode.SMART` (`overlay_autoclick_smart_controls.xml`).
  - Added fullscreen `DumbStepBriefView` preview + bottom Brief Pager (`prev`/`next`/`move_prev`/`move_next`/`try`/`edit`/`delete`), `GestureRecorder` live tap-vs-swipe capture, Type Choice (`Copy`/`Click`/`Swipe`/`Wait`), cross-scenario Copy picker, precision picker re-entry, single-step `ScenarioEngine.testRegularAction` testing, and in-overlay Scenario Settings modal.
- **Name-Only Regular Editor (`fragment_autoclick_regular.xml`, `RegularConfigFragment.kt`, `AutoClickViewModel.kt`)**:
  - Simplified the Regular configuration screen to scenario Name editing + Save + Launch Overlay while preserving stored steps and timing parameters managed from the in-overlay menu; removed unused `RegularStepsAdapter.kt`.
- **Release Versioning**: Bumped `app/build.gradle.kts` to `versionCode = 18`, `versionName = "1.17"` (`applicationId = "com.sanctum.tower"`).

### v1.18 Update — Simple Overlay Actions Panel, Inline Detail View, Draggable Settings & Recording Fixes (`com.sanctum.tower.autoclick`)
- **Overlay Visibility & Scenario Settings Polish (`SimpleOverlayController`, `dialog_autoclick_dumb_settings.xml`)**:
  - Removed the `'Actions layer hidden'` Toast on Eye-off toggle (leaving clean toggle + debug log only).
  - Removed the `Step interval (ms)` field (`et_dumb_interval`) from the in-overlay Scenario Settings dialog while preserving `intervalMs` (`500L` default) in data/engine serialization; added horizontal drag header (`header_dumb_settings_drag`) so Scenario Settings drags left/right across the screen with per-orientation `dumb_settings_{port|land}_x` persistence clamped to screen bounds.
- **Unified Ordered Actions Panel & Inline Action Detail (`dialog_autoclick_dumb_actions_panel.xml`, `DumbActionsListAdapter`, `EdgeGlowToggleButton`)**:
  - Added a drag-to-reorder Ordered Actions Panel (`ItemTouchHelper` `UP | DOWN` on `#1..#N` rows, delete, and `+ Add`) reachable from both Scenario Settings `Open Actions (N)` and the Actions Submenu pager header / List button (`ic_outline_format_list_numbered`), styled in Blue Archive Night glass (zero blur).
  - Converted `DumbStepBriefView` into an all-markers layer rendering all scenario Click & Swipe markers simultaneously (`#1..#N` + `∞` indicator, highlighted active selection + animated traveler).
  - Added in-panel Action Detail mode supporting custom action `Name`, Duration, Repeat count (`>= 1`) + `EdgeGlowToggleButton` **Infinity (`∞`)** toggle (inward edge halo fill ON `0f->1f`, outward recede OFF `1f->0f`, zero blur), live non-final unlimited blocking warning banner (`tv_detail_infinite_warning` + adapter row warning), Repeat delay (`ms`), Click/Swipe coordinate editing & screen-pick roundtrips preserving unsaved drafts, `Try` (strictly 1 repetition via `ScenarioEngine.testRegularAction`), `Cancel`, and `Save`.
- **Model, Storage, Engine & Recording Reliability (`AutoClickModels`, `AutoClickRepository`, `ScenarioEngine`, `GestureRecorder`)**:
  - Extended `RegularAction` (`Click`, `Swipe`, `Pause`) with backward-compatible JSON persistence for `name`, `repeatCount`, `isInfinite`, and `repeatDelayMs`, and executed per-action repeat counts / unlimited loops & repeat delays in `ScenarioEngine.runRegular`.
  - Fixed `DumbStepBriefView.isRecording` flag leak across `toggleRecordingMode()` callbacks & submenu exits, auto-unhid the brief layer when inserting/recording actions, replaced silent `recorded == null` drops with warning log + Toast (`autoclick_dumb_record_cancelled`), added `24dp` min swipe distance (`MIN_SWIPE_DISTANCE_DP`) & trailing-up / missed-down guards in `GestureRecorder`, and added targeted `AutoClickLog` tracing.
- **Release Versioning**: Bumped `app/build.gradle.kts` to `versionCode = 19`, `versionName = "1.18"` (`applicationId = "com.sanctum.tower"`).

### v1.19 Update — Deferred Scenario Drafts, Static Settings Modal & Real-Time Overlay Refresh (`com.sanctum.tower.autoclick`)
- **Deferred Scenario Drafts & Editor Exit Navigation (`AutoClickRepository`, `AutoClickViewModel`, `RegularConfigFragment`, `SmartConfigFragment`, `SmartEventFragment`)**:
  - New Regular and Smart scenarios are created as in-memory `pendingDrafts` instead of writing immediately to `scenarios.json`; pressing **Back / Up** discards never-saved drafts (and deletes orphaned Smart template files) while preserving auto-save on pause for already-saved scenarios.
  - Tapping **Save** commits the scenario and returns automatically (`popBackStack()`) to the scenario list; tapping **Launch Overlay** validates grants first, commits if granted, starts `AutoClickForegroundService.startOverlay(...)`, and exits the edit screen cleanly.
- **Static Centered Scenario Settings Modal (`SimpleOverlayController`, `dialog_autoclick_dumb_settings.xml`, `strings.xml`)**:
  - Removed horizontal Scenario Settings dragging (`header_dumb_settings_drag`, `autoclick_dumb_settings_drag_hint`, `attachDraggableSettingsOverlay()`, and `dumb_settings_{port|land}_x` prefs) and restored centered modal backdrop framing (`dialog_dumb_settings_backdrop` + `attachModalOverlay`), while preserving `DumbActionsListAdapter`'s vertical `ItemTouchHelper` (`UP | DOWN`) action reordering.
- **Real-Time Picker-Add List & Marker Refresh Fix (`SimpleOverlayController`, `AutoClickFloatingOverlay`, `AutoClickForegroundService`)**:
  - Fixed the stale-overwrite race where `AutoClickFloatingOverlay.updateStatus()` passed an unrefreshed `activeScenario` into `SimpleOverlayController.updateStatus()`, reverting newly picked actions before `renderBriefState()` rendered. Synchronized `activeScenario` in `onScenarioUpdated`, passed `null` scenario on status refreshes, hoisted `actionsPanelAdapter` + panel view refs with `refreshListUi()` and `refreshStepUi()` (`briefScreenView` visibility, `renderBriefState()`, `briefPreviewView?.invalidate()`), and added `AutoClickLog` diagnostics across picker confirm/hide and UI refresh steps.
- **Release Versioning**: Bumped `app/build.gradle.kts` to `versionCode = 20`, `versionName = "1.19"` (`applicationId = "com.sanctum.tower"`).

### v1.20 Update — Unlimited Scenario Settings, Auto-Open Detail, Live Draft Preview, Contextual Back & Visual Polish (`com.sanctum.tower.autoclick`)
- **Scenario Settings Unlimited Toggles & Liquid Perimeter Toggle Visuals (`AutoClickModels`, `AutoClickRepository`, `ScenarioEngine`, `AutoClickListAdapter`, `EdgeGlowToggleButton`, `dialog_autoclick_dumb_settings.xml`, `SimpleOverlayController`)**:
  - Updated `RegularScenario` defaults from `0` to `1` (`repeatCount = 1`, `repeatUnlimited = false`, `maxDurationMinutes = 1`, `maxDurationUnlimited = true`) with backward-compatible JSON decode migration (`<= 0` -> unlimited) and whole-list-pass outer `ScenarioEngine.runRegular()` execution honoring `repeatUnlimited` / `maxDurationUnlimited`.
  - Added unlimited `EdgeGlowToggleButton` toggles beside `Repeat count` and `Max duration (min)` in Scenario Settings (reusing `syncInfiniteUi` disable/dim/hint behavior) and dropped parenthetical `(0 = ...)` explanations from labels.
  - Replaced `EdgeGlowToggleButton` inward fill glow with a zero-blur liquid `#5CC8FF` clockwise perimeter outline animation over a crisp `#EEF5FF` white outline (draining counter-clockwise when turned off, no icon-tint or fill shift) across all unlimited toggles.
- **Auto-Open Action Detail, Save-Only Detail Footer & Live Pick-on-Screen Preview (`SimpleOverlayController`, `dialog_autoclick_dumb_actions_panel.xml`)**:
  - Adding an action via Click, Swipe, or Copy picker from either submenu `+` or panel `+ Add` immediately opens Action Detail for the inserted step (picker/copy cancel still returns to the previous list/submenu).
  - Injected `detailPreviewOverride` into `DumbStepBriefView.setActionsPreview` when `Pick on Screen` returns a draft coordinate/swipe, updating on-screen markers live before Save.
  - Removed both `btn_detail_cancel` and `btn_detail_try` from the Action Detail footer (leaving `Save` only, while preserving Brief Pager `btn_brief_try` / `onTryAction` / `ScenarioEngine.testRegularAction`), and ensured Header Back, System Back, Close (`X`), and Backdrop tap revert uncommitted draft markers on screen.
- **Contextual Back Navigation & Pointer Visual Polish (`SimpleOverlayController`, `DumbStepBriefView`, `SwipeGesturePickerView`)**:
  - Tracked `actionsPanelOpenedFromSettings` across Detail/List and picker roundtrips so closing the Actions panel returns directly to Scenario Settings (with updated `Open Actions (N)` count) only when opened from Settings.
  - Added a smooth zero-blur `#5CC8FF` ripple ring `ValueAnimator` to the selected Click marker in `DumbStepBriefView` and unified Swipe Start/End markers, waypoints, and traveler glow to the Sanctum halo-blue palette in both `DumbStepBriefView` and `SwipeGesturePickerView` (preserving red recording-mode corner brackets in `DumbStepBriefView`).
- **Release Versioning**: Bumped `app/build.gradle.kts` to `versionCode = 21`, `versionName = "1.20"` (`applicationId = "com.sanctum.tower"`).

### v1.21 Update — CI APK Signature Scheme v3.1 Pipeline & Inspector Signature Schemes Summary (`com.sanctum.tower.scanner`, `com.sanctum.tower.ui.details`)
- **APK Signature Scheme v3.1 Release Signing Pipeline (GitHub Actions `.github/workflows/build-apk.yml`)**:
  - Uses a second descendant key alias (`sanctum-tower-v31`) inside the existing release keystore while keeping the original `sanctum-tower` key in **V1, V2, and V3** (`--rotation-min-sdk-version 33`) so existing installs on Android 6–12 (including Android 11) and rotated Android 13+ updates install seamlessly without clean installs.
  - Generates `lineage.bin` dynamically during each CI run via `apksigner rotate` (`--old-signer` `sanctum-tower` -> `--new-signer` `sanctum-tower-v31`), re-signs the aligned release APK in-place with `--v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled true --rotation-min-sdk-version 33 --lineage lineage.bin --next-signer`, producing V1 + V2 + V3 (`0xf05368c0`) + V3.1 (`0x1b93ad61`) + `.idsig` V4 sidecar, and verifies with `apksigner verify --verbose --print-certs`.
  - No changes required to `app/build.gradle.kts` `signingConfig` fallback logic.
- **Inspector Signatures Tab "Signature Schemes" Summary (`ApkSignatureSchemeScanner`, `AppDetailsModel`, `AppDetailsViewModel`, `SignatureAdapter`, `item_detail_signature_summary.xml`)**:
  - Added self-contained `ApkSignatureSchemeScanner` (`com.sanctum.tower.scanner`) reading `ApplicationInfo.sourceDir` directly (no root, bounded ZIP + EOCD/footer scan): detects **V1** via top-level `META-INF/*.SF` + `*.RSA|DSA|EC`, and scans `"APK Sig Block 42"` pair IDs for **V2** (`0x7109871a`), **V3** (`0xf05368c0`), and **V3.1** (`0x1b93ad61`); never claims V4 from APK-only parsing and falls back safely to `"Unknown"` if unreadable/corrupt.
  - Wired scanning into `AppDetailsViewModel.fetchDetailsWithRules()` and upgraded `SignatureAdapter` (`AppDetailsAdapters`) to render a Sanctum Night glass summary card (`item_detail_signature_summary.xml`, zero blur, tap-to-copy formatted value e.g. `"V2 + V3 + V3.1"`) at row 0 above existing `CertificateEntry` cards.
- **Release Versioning**: Bumped `app/build.gradle.kts` to `versionCode = 22`, `versionName = "1.21"` (`applicationId = "com.sanctum.tower"`).

---

## 4. Architectural Guardrails & Quality Assurance

### 4.1 Non-Negotiable Guardrails
1. **Blue Archive Night Glass Theme (Zero Blur)**:
   - Palette Tokens: Deep navy base (`#0A1120`), card surface (`#0F1A2E`), high-elevation surface (`#1A2844`), light-blue accent (`#5CC8FF`), halo cyan (`#79D2FF`), thin borders (`#253E66`).
   - Glass Discipline: Translucent solid colors (85%–95% opacity) with 1dp thin borders.
   - **STRICTLY ZERO BLUR**: Never introduce `RenderEffect.createBlurEffect()`, `window.setFlags(FLAG_BLUR_BEHIND)`, or `backdrop-filter`. No blurred backgrounds on cards, dialogs, bottom sheets, or app bars.
2. **Absolute Offline Privacy**:
   - `android.permission.INTERNET` must **NEVER** be added to `AndroidManifest.xml`.
   - Zero telemetry, analytics, crash loggers, or tracking SDKs.
3. **Clean UI & No Platform Links**:
   - No external hyperlinks, GitHub stars badges, F-Droid links, Weblate links, or store URLs.
   - All external references replaced with plain-text copyable strings (e.g. ADB commands, package names).
   - About screen maintains plain-text GPL-3.0 attribution acknowledging Hail, AppManager, and Smart-AutoClicker (Klick'r).
4. **Preservation of Freeze Core**:
   - The freeze engine (`AppManager.kt`, `HPackages.kt`, `HShizuku.kt`, `HShell.kt`, `HPolicy.kt`, `HDhizuku.kt`, `HailApi.kt`, `DirtyDataUpdater.kt`) must remain 100% operational across all working modes.
   - Every frozen app must continue to unfreeze in the exact same mode it was frozen in.
5. **Single-Module Build & Release Pipeline**:
   - Maintain the single-module structure (`app`).
   - Android SDK targets: `compileSdk 36`, `targetSdk 36`, `minSdk 23`.
   - Build environment: Release builds (R8, shrinking) run strictly in GitHub Actions — never in AI Studio.

---

### 4.2 Per-Phase Acceptance Checklist
Before marking any phase complete, it must satisfy all 6 gates:
- [ ] **Freeze Continuity Gate**: All 5 freeze modes (Disable, Hide, Suspend, Stop, Uninstall) verify functional.
- [ ] **Theme Gate**: Every new view conforms to Blue Archive Night glass styling with zero blur.
- [ ] **Language Gate**: 100% English UI copy; no missing string resources.
- [ ] **Privacy Gate**: Manifest inspection verifies no `INTERNET` permission added; no network calls compiled.
- [ ] **Zero-Link Gate**: No clickable external URLs or browser intents added.
- [ ] **Build Gate**: Local lint and compilation succeed without deprecation blockers or R8 errors.

---

### 4.3 Rollback & Isolation Strategy
- **Modular Packaging**: Every phase resides in its own isolated subpackage under `com.sanctum.tower.*` (e.g. `com.sanctum.tower.ui.details`, `com.sanctum.tower.apk`, `com.sanctum.tower.scanner`).
- **Feature Flagging**: New features must be cleanly decoupled from `MainActivity` using feature flags in `HailData` so they can be toggled off or hidden if unstable.
- **Git Isolation**: Each phase developed on a dedicated git branch (`feature/phase-1-details`, etc.). If a phase introduces regressions, it can be reverted via standard git revert without touching the core freezing codebase.

---

## 5. Decisions Required from Sensei (User) & Unverified Items

### 5.1 Critical Decisions for Sensei
1. **Primary Interaction in Apps List**:
   - *Option A (Recommended)*: Tapping an item continues to toggle freeze/selection; tapping an info button or long-press context menu opens the new App Inspector (Phase 1).
   - *Option B*: Tapping an item opens App Inspector directly; freeze/unfreeze is toggled via an action button inside the Inspector.
2. **Language Conversion Strategy**:
   - *Option A (Recommended)*: Convert all imported AppManager Java classes into idiomatic Kotlin. Ensures complete null-safety, coroutine synergy, and uniform code style.
   - *Option B*: Retain Java files in `app/src/main/java` and call from Kotlin. Faster porting, but introduces platform types and nullability risks.
3. **Phase 1 Component Blocking Depth (Phase 6)**:
   - *Option A (Recommended)*: Standard Android `PackageManager.setComponentEnabledSetting` via Shizuku/Root.
   - *Option B*: Full Intent Firewall (IFW) file writing (`/data/system/ifw/`). Requires root and carries higher device incompatibility risks.
4. **Execution Phasing Scope**:
   - Does Sensei approve starting with **Phase 1 (App Inspector)** and **Phase 2 (Split APK Backup)** first before evaluating deeper privilege layers?

---

### 5.2 Items Marked TO VERIFY Against AppManager Repo
Before starting execution of each phase, the following exact paths and contracts must be verified against the `Guralt/AppManager` source:
- `[TO VERIFY]` Exact package paths and class names for `AppDetailsViewModel`, `ComponentUtils`, and `ApkUtils`.
- `[TO VERIFY]` The exact JSON schema and file size of `trackers.json` in AppManager v4.1.1 assets.
- `[TO VERIFY]` Degree of coupling between `AppDetails` and AppManager's internal `libcore` utilities.
- `[TO VERIFY]` Hidden-API dependencies inside AppManager's APK parser to ensure 100% compatibility with Sanctum's `HiddenApiBypass`.
- `[TO VERIFY]` Signature / Certificate formatting methods (`CertUtils`) for SHA-256 and MD5 fingerprint display.

---

*Plan formulated for Sanctum Tower v1.0. Awaiting Sensei's review and approval before any code or build execution.*

---

### v1.22 Update — Mode/Sequence Renames, Neural Bubble & Hologram Sequence Panel
- **UI Terminology Renames**: Updated all user-facing strings to **Assist Mode** (formerly Regular Mode), **Neural Mode** (formerly Smart Mode), and **Sequence** (formerly Scenario), while preserving backward-compatible JSON `"mode"` tokens (`REGULAR` / `SMART`), repository schemas, and backup compatibility.
- **Simplified Neural Editor (`SmartConfigFragment`, `fragment_autoclick_smart.xml`)**: Reduced the in-app Neural Sequence editor to **Sequence name** and **Bubble opacity** (`15%–100%`, applied strictly to the floating Neural bubble).
- **Neural Floating Bubble (`NeuralBubbleView`, `NeuralOverlayController`)**: Replaced the legacy floating card with a hollow broken-halo `#5CC8FF` ring bubble supporting adjustable opacity, full-screen drag, an invisible **bottom 15% height × center 35% width** auto-off drop zone (stopping execution and exiting the overlay), single-tap Play/Pause with silent no-op when unconfigured, continuous clockwise arc rotation while running, and long-press expansion.
- **Hologram Sequence Panel (`dialog_autoclick_neural_panel.xml`, `NeuralOverlayController`)**: Animated Night glass modal emerging from and returning to the bubble's coordinates, hosting separate **Events** and **Triggers** sections wired into `SmartEvent`s (with inline detail editors and screen/template pickers), **Preferences** (`Anti detection` and `Keep screen on` via `FLAG_KEEP_SCREEN_ON`), and device-adaptive **Detection resolution** steppers + slider scaled dynamically from real `WindowManager` display metrics (`BitmapTemplateMatcher` updated to scale against `max(screenW, screenH)`).
- **Bundled Visual & Copy Fixes**: Restored `EdgeGlowToggleButton` active icon tinting (`#5CC8FF` ON / `#EEF5FF` OFF) synced with border animation progress and updated the About tagline (`app_slogan`) to **Authority Control** (`versionCode = 23`, `versionName = "1.22"`).

---

### v1.23 Update — Fast Apps List First-Load
- **Deferred Background Label Warm-Up (`AppsViewModel`)**: Removed the blocking upfront `AppIconCache.getLabel()` loop over all installed packages from `updateAppList()` so `HPackages.getInstalledApplications()` posts immediately; reordered `filterList()` to evaluate type/frozen flags and empty-query short-circuits before resolving labels, and moved remaining label warm-up to a cancellable post-paint background coroutine (`scheduleLabelWarmup()`).
- **Single-Flight Load Guard (`AppsViewModel`)**: Added a coalescing `loadJob` guard across `updateAppList()` and `refreshIfStale()` so `init` + `Fragment.onResume()` no longer trigger concurrent duplicate `PackageManager` scans on initial launch.
- **Defensive Loading Halo Cleanup**: Added `try / finally` guards in `updateAppList()` and `updateDisplayAppList()`, a null-list fallback in `updateDisplayAppList()`, and `_isInitialLoading.postValue(false)` inside `finishRefreshing()` (`versionCode = 24`, `versionName = "1.23"`).


