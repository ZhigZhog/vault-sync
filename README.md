# Vault Sync

Cron-style Git sync for folders on Android — built to put Obsidian vaults on
GitHub with no subscription and no Obsidian plugin. Multi-vault, WorkManager
schedule, survives reboots, and never corrupts a repo.

## Why

- `obsidian-git` on Android runs on `isomorphic-git` (pure JS inside the
  renderer): OOM-killed mid-write → stranded `index.lock` → dead repo. It also
  only runs while Obsidian is open.
- Sync apps in the store throttle free tiers or cap vault count.
- This app uses **JGit** (the Eclipse/Gerrit engine) in a real background
  worker — sync runs whether or not Obsidian is open.

## How it syncs

Every interval, per enabled vault:

1. `status` scan (single walk — targeted `add`/`rm`, batched index writes)
2. Commit staged changes as `vault sync (<device>): <timestamp>`
3. Fetch + merge `origin/<branch>` — on conflict, remote wins and the local
   file is parked as `name (conflict <ts>).ext`
4. Push

Self-healing: stranded `index.lock` files older than the current run are
deleted and retried. All runs serialize on one process-wide lock. FUSE-tuned
repo config (`checkStat=minimal`, `filemode=false`, `symlinks=false`,
`trustctime=false`) is written on open — without it /sdcard's stat data makes
JGit re-hash every file each run.

## Setup

1. Install the APK (sideload) — grant **All files access** + notifications
2. Paste a GitHub PAT (`repo` scope)
3. Add a vault: name, folder path (`/storage/emulated/0/Documents/...`),
   remote URL, branch, interval (min 15 min)
4. Missing folders clone automatically; non-empty folders without `.git`
   init + seed from the remote

## Build

Requirements: JDK 17–24 (JBR 25 breaks Gradle's Kotlin DSL parser),
Android SDK with `platforms;android-35`, `build-tools`.

```sh
gradle assembleDebug            # sideloadable debug APK
gradle bundleRelease            # .aab for Play Console
```

Outputs land in `app/build/outputs/`.

## Permissions

`INTERNET`, `MANAGE_EXTERNAL_STORAGE` (JGit needs real filesystem paths —
SAF can't serve it), `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`,
`WAKE_LOCK`.

## Stack

Kotlin · JGit 6.10 · WorkManager · EncryptedSharedPreferences · org.json

## Play Store assets

- `play-assets/` — icon (512x512), feature graphic (1024x500), screenshots
- `docs/privacy-policy.html` — privacy policy page (serve via GitHub Pages)
- `keystore.properties.template` — fill in for release signing (real file is gitignored)
- Signed AAB: `gradlew bundleRelease` -> `app/build/outputs/bundle/release/app-release.aab`

Store listing notes:
- Category: Tools. Content rating: Everyone.
- `MANAGE_EXTERNAL_STORAGE` requires a Play Console declaration + demo video (allowed category: backup/restore apps).
- Personal dev accounts created after Nov 2023 need a 14-day closed test with 12+ opted-in testers before production.
