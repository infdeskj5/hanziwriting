# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Single-module Android app (`:app`, package `com.infdesk.hanziwriting`) for practicing Chinese character writing. Kotlin 1.9.22 + Jetpack Compose (Material 3) + Room (via KSP), JDK 17, minSdk 26 / targetSdk 34. The only tests are JVM unit tests in `app/src/test` (`./gradlew testBenchUnitTest`). There are no instrumentation tests.

## Build commands

```bash
./gradlew assembleBench          # non-debuggable "bench" APK: the default variant and what CI ships
./gradlew assembleDebug          # debuggable APK, local debugging only
```

- `bench` is a release-derived, non-debuggable build type signed with the debug key, marked `isDefault`. Debuggable builds get much less ART optimisation and are visibly slow on the large HSK/TOCFL lists, so Compose timings from debug builds are not meaningful.
- `app/debug.keystore` is committed on purpose: all builds (debug and bench, CI and local) share one signing key so APKs install as in-place updates and keep the user's database, lists and compiled code. Do not delete or regenerate it.
- `BuildConfig.BUILD_ID` is the first 7 chars of `GITHUB_SHA` (or `local`), so exported diagnostic reports show which commit is running.

## Data pipeline (important)

The app's data is mostly generated at build time, not at runtime:

1. CI (`.github/workflows/android.yml`, manual `workflow_dispatch` only) downloads MakeMeAHanzi `graphics.txt`, the HSK 3.0 JSON, TOCFL vocabulary (LinZi JSON, falling back to the ivankra CSV) and the Tatoeba Mandarin/English exports (`cmn_sentences`, `eng_sentences`, `cmn-eng_links`, `.tsv.bz2`) into `app/src/main/assets/`. `cedict_ts.u8` and `dictionary.txt` are committed.
2. `scripts/build_prebuilt_db.py` (standard library only) builds two SQLite files:
   - `hanzi_database_prebuilt.db`: the full Room DB, loaded with `createFromAsset`
   - `hanzi_vocabulary_metadata.db`: curriculum tables only, used to upgrade older installs
3. CI then deletes the raw source assets so only the prebuilt DBs ship in the APK, and copies `scripts/DATA_ATTRIBUTION.txt` into assets.

Run it locally from the repo root (download the same source files first):
```bash
python scripts/build_prebuilt_db.py --assets-dir app/src/main/assets \
  --output app/src/main/assets/hanzi_database_prebuilt.db \
  --metadata-output app/src/main/assets/hanzi_vocabulary_metadata.db
# add --validate-only to check the existing output
```

**The schema is defined in two places:** the Room entities/`AppDatabase` (`data/`) and `MAIN_SCHEMA` in the Python script. They must match exactly, including Room's default index names, or Room schema validation fails. The script writes `PRAGMA user_version` (`ROOM_DATABASE_VERSION`, currently 3), and Room then migrates the copied asset up to `AppDatabase`'s version (currently 6) with the `MIGRATION_*` objects. When you change the schema, update the entities, add a Room migration, update the script's schema/version, and change the CI cache key (`hanzi-room-db-vN`) if the inputs or hashed files do not change.

`AppDatabase` uses `fallbackToDestructiveMigration()`, so a missing migration silently wipes user lists. Always add one.

### Startup initialization

`MainActivity` asks `DatabaseInitializer.needsInitialization()` (SharedPreferences `hanzi_init` / `init_version` compared with `CURRENT_INIT_VERSION`) before the first frame. Init then takes one of three paths:
- prebuilt DB present: check row counts only
- prebuilt DB missing (local builds without the pipeline): `AssetParser` slowly parses `dictionary.txt`/`graphics.txt` on the device as a development fallback
- curriculum tables empty (an upgraded install): `ATTACH` the metadata DB and copy it with SQL
- `dictionary_entries` or `example_sentences` empty (an upgraded install): copy the prebuilt asset to cache, `ATTACH` it and copy those tables with SQL

Bump `CURRENT_INIT_VERSION` when existing installs must run init again.

## Architecture

- `data/`: Room entities (`HanziCharacter`, `HanziGraphics` with raw MakeMeAHanzi JSON, `PracticeList`/`ListItem`, `HanziWordForm` for simplified↔traditional, `VocabularyEntry` for HSK/TOCFL levels, `DictionaryEntry` with every CC-CEDICT line unmerged (`hanzi_characters` keeps only one row per simplified form, so the last pronunciation wins there; Word Details fuses `dictionary_entries` by pronunciation via `utils/DictionaryReadings`), `ExampleSentence` (Tatoeba sentence, one English translation, and `tokens`: the sentence split into CC-CEDICT words by the build script's fewest-words segmenter, joined by `|`), and `StudyListBinding` linking a curriculum level to an auto-created list). There is one `HanziDao`.
- `ui/`: all Compose screens. Navigation does **not** use Navigation-Compose. `HanziWritingApp()` in `MainScreen.kt` keeps routing in `remember` state (`wordBackStack`, `practiceCharacter`, `practiceListId`, `listContentsId`, `customPracticeItems`, `settingsPage`) and derives a `displayState` from it. The three top-level tabs switch only by tapping the bottom bar (`currentScreen`); there is deliberately no swipe/pager, because the pager stuttered on first use. The tabs layer (current tab plus the bottom bar) stays composed and laid out at all times; child pages are an opaque `Surface` layer drawn over it (the tabs layer is hidden with alpha 0 and cleared semantics). Do not go back to swapping the tab page out for child pages: rebuilding it on return showed the results and bar one frame out of place. The Lists screen lays its cards out itself (custom `Layout`, not `LazyColumn`/`animateItemPlacement`) and animates them to slots computed by `utils/ListReorder`, which is unit tested. Word Details also shows example sentences (tapping a word opens it) and, for single characters, collapsible "Words with" and "Characters with" sections; they load in the same effect as the dictionary data so a restored scroll position is exact, and each back-stack page keeps its scroll and expanded sections in a `WordPageState`. Settings does not scroll when it fits (`FitOrScrollColumn`); its practice toggles and app/data-source info are the child pages Options and About (`SettingsPages.kt`). Search, Lists and List Contents state (items, scroll position) is hoisted there so it survives drill-down. The list display order is kept separately in SharedPreferences (`hanzi_list_order`).
- Practice flow: `PracticeViewModel` runs a sequence of `PracticePhase` steps whose clues fade out: watch and trace, guided trace, trace, structure quiz, faint outline, recall with delayed hints, memory with no hints, and an end-of-session `REVIEW` in one-character-at-a-time mode. The step order is computed from sort keys at every move, so characters that finish loading or are skipped never corrupt the position. The structure quiz runs only when `isStructureQuizUsable` accepts the decomposition (no `？`, no `⿻`, exact parse, every component owns a stroke). Both practice settings default to on (`PracticePreferences.*_DEFAULT`). Stroke drawing is in `HanziCanvas`/`AnimationCanvas`, and `utils/StrokeEvaluator` matches strokes. Success counts are stored in `ProgressStore` (SharedPreferences).
- `utils/`: `IdsParser` (character decomposition), `PinyinUtils`, `HanziTransform`, plus the diagnostics stack.
- Note: `ui/AppState.kt` and `ui/ProgressStore.kt` declare `package com.infdesk.hanziwriting.utils` even though they live in `ui/`. Import them from `utils`.

## Diagnostics

Performance and bug investigation relies on on-device logs, not adb:
- `DebugLog` writes to logcat and to `filesDir/debug_log.txt` (truncated after 512 KB). Settings shares the log through a `FileProvider`.
- `Diagnostics` is measurement-only instrumentation (marks, list-open sequences, DB report, StrictMode, animation counts) and must not change app behaviour.
- `CrashHandler` captures uncaught exceptions.

CI uploads no workflow artifacts. Each run builds only the bench APK and attaches it to a GitHub Release (`HanziWriting-<tag>.apk`), which is installed on a phone. Use the `draft` input for test builds.
