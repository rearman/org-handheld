# org-palm: performance, correctness, & hardening roadmap

`DESIGN.md` is the spec. Initial feature phases 1 to 7 (w/ 1b) are complete. This file is the active roadmap from the full project audit, ordered **performance first** from build/architecture down to loop-level allocations, plus correctness bugs and agent-doc cleanup.

Each phase is designed to land independently in one or more clean commits and pass CI (`gradle :org-core:test :app:testReleaseUnitTest :app:assembleRelease --stacktrace` once Phase 1 updates CI). Because this machine has no local JDK, Gradle, or Android SDK, **verify every edit by careful static reading** (imports, nullability, visibility, Compose compiler rules, and exact test assertions) before handing back to the user.

---

## Ground rules for every phase

* **Build only what the user asks for.** Each rule, field, check, & screen traces to a request or an approval of the user's; any other idea goes to the user in one line first.
* **Interoperability w/ Emacs comes first.** The app reads & writes a file as Org would, under the user's settings. Where Emacs & `DESIGN.md` differ, the code follows Emacs, & `DESIGN.md` is corrected in the same change. The app invents no structure or behavior that Org lacks; form text goes into the file as typed, & Org reads it as it would read the same text typed in Emacs.
* **The settings come from the user's Emacs init**, `~/.emacs.d/init.el` (the Org settings sit near its lines 185 to 265). `OrgSettings.STARTING` & the settings block atop `tools/make-fixtures.el` (under which every case runs) mirror it, & the table in `DESIGN.md` section 3 ("Emacs settings") lists the values. Ere each phase, reread the Org settings of `init.el`; a changed value changes all three in one pass.
* **Sync is git in Termux:** a pull, a string of edits, a push. The app writes no `:ID:` & keeps no state that a sync could break.
* **Every write test compares against Emacs.** A new write path gets a case in `tools/make-fixtures.el`, run by Org's own command under the user's settings, & a test that compares bytes. Run `emacs --batch -l tools/make-fixtures.el` twice; the second run must give no diff.
* **Keep `:app` logic testable on the JVM.** Pure layout, filtering, agenda, cache, & codec logic belongs outside Compose composables & gets JUnit 4 unit tests under `:app:test`.
* **Performance invariants:**
	* Never run SAF I/O, `OrgFile.entries`, `Agenda.days()`, `Filters.rows()`, or `Alarms.rescheduleCached()` on the Main thread.
	* Keep `:org-core` model types deeply immutable so Compose stability config remains sound.
	* Avoid per-line regexes or per-frame `snapshotFlow` state writes in hot paths.
* **Conventions:** Indent w/ tabs in `.kt`, `.kts`, `.el`, `.md`, `.xml`; 2 spaces in `.yml`. Colocated `jj` repository (push release tags w/ `git`): commit, tag, describe, & push only on the user's explicit word.

---

## Phase 1 — Build, Runtime, Main-Thread Stalls, & Docs (Highest Leverage)

Goal: unlock R8 + Compose stability, eliminate the worst Main-thread stalls/ANR risks, and bring agent docs into sync.

### 1.1 Enable R8, Resource Shrinking, & Compose Stability (`app/build.gradle.kts`, `gradle.properties`)
* `app/build.gradle.kts` (`release` block, lines 35–38):
	* Set `isMinifyEnabled = true`, `isShrinkResources = true`, and `proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")`.
	* Create minimal `app/proguard-rules.pro` (manual `org.json` + DataStore Preferences + AAPT2 manifest keep rules need no reflection rules; add `-dontobfuscate` only if readable stack traces are desired, or keep standard R8 optimization).
* `app/build.gradle.kts` (top-level `composeCompiler` block):
	* Add `composeCompiler { stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf")) }`.
	* Create `app/compose-stability.conf` containing:
		* `java.time.*`
		* `com.rearman.orgpalm.org.*`
	* Verify before adding that no class in `com.rearman.orgpalm.org` exposes mutable `var` properties or mutable collections publicly.
* `gradle.properties`:
	* Bump `org.gradle.jvmargs=-Xmx3072m -Dfile.encoding=UTF-8` (R8 headroom).
	* Add `org.gradle.parallel=true`, `org.gradle.caching=true`, `org.gradle.configuration-cache=true`.

### 1.2 CI & Manifest Hygiene (`.github/workflows/build.yml`, `app/src/main/AndroidManifest.xml`)
* `.github/workflows/build.yml`:
	* Combine lines 34 & 40 into one Gradle invocation targeting release tests alone (avoids compiling/testing `:app` twice): `gradle :org-core:test :app:testReleaseUnitTest :app:assembleRelease --stacktrace`.
	* Add `timeout-minutes: 20` on `build` and workflow-level `concurrency` (`group: ${{ github.workflow }}-${{ github.ref }}`, `cancel-in-progress: ${{ github.ref_type != 'tag' }}`).
	* Guard release steps (lines 64 & 78) with `github.ref_type == 'tag' && startsWith(github.ref_name, 'org-handheld-v')`. Split release publishing into a dependent `release` job so branch builds run with `permissions: contents: read`.
* `app/src/main/AndroidManifest.xml`:
	* Add `android:allowBackup="false"` on `<application>` (prevents backing up plaintext alarm titles/times in `SharedPreferences("alarms")` and broken SAF URIs).
	* Change `android:theme` to `@android:style/Theme.DeviceDefault.DayNight.NoActionBar` to avoid a white cold-start flash in dark mode.

### 1.3 Fix Main-Thread Stalls & Boot ANR (`AppModel.kt`, `Alarms.kt`, `Center.kt`)
* **`AppModel.kt:113–122` (`OrgFile.entries` lazy race):**
	* Force `entries` eagerly inside `walkLocked()` on `Dispatchers.IO`: `OrgFile.parse(f.path, storage.read(uri), s).also { it.entries }` **before** assigning `loadedFlow.value`. This prevents Compose on the Main thread from running `buildEntries()` or blocking on `SynchronizedLazyImpl` against `Alarms.schedule()`.
* **`Alarms.kt:93–100, 137–164, 254–268` (`BootReceiver` Main-thread ANR):**
	* Remove the synchronous `Alarms.rescheduleCached(context)` call from `BootReceiver.onReceive()`.
	* Run `rescheduleCached(appContext)` inside `rescheduleAsync()` on `Dispatchers.IO` before `scheduleFromDisk(appContext)`.
	* Coalesce concurrent `rescheduleAsync()` broadcasts (e.g., `TIME_CHANGED` + `TIMEZONE_CHANGED`) so two SAF walks don't run simultaneously, and wrap the `goAsync()` coroutine body in `withTimeoutOrNull(8_000L)` so `result.finish()` always completes before Android's ~10s BroadcastReceiver timeout.
* **`Center.kt:20–58` (per-pixel `snapshotFlow` + `MutableState` writes):**
	* Replace the continuous `snapshotFlow { ... }.collect { center = it }` loops in `rememberCenteredScrollState` and `rememberCenteredListState` so zero state writes or `visibleItemsInfo` scans happen during active flings.
	* Either compute the center lazily inside a custom `Saver`'s `save = { ... }` callback (storing the saved center in a plain non-`State` holder for restoration on mount) or update only when `snapshotFlow { state.isScrollInProgress }` transitions to `false`.

### 1.4 Synchronize Agent & Project Docs (`CLAUDE.md`, `agents.md`, `DESIGN.md`)
* `CLAUDE.md`: Replace the stale duplicated body (which falsely claims `This is a jj repository` on line 25 and omits `MainActivity.kt`, `Center.kt`, `CalendarLayout.kt`, `.xml`) with a short pointer to `agents.md` so there is one source of truth.
* `agents.md`: Remove the stale `PLAN.md` parenthetical on line 3; add `CalendarLayout.kt` and `CalendarLayoutTest` to the `:app` stack list; add the JVM-testability & performance invariants from Ground Rules above; update the CI command to match 1.2.
* `DESIGN.md`: Update lines 203–204 (CI runs `:org-core:test`, `:app:testReleaseUnitTest`, `:app:assembleRelease` + releases), line 78 (add `lognoterepeat`, `lognotereschedule`, `lognoteredeadline`), and line 190 (mention `out.fd.sync()` & `last-write-backup.org`).

---

## Phase 2 — `:org-core` Hot-Path Performance & Correctness

Goal: dramatically speed up `OrgDocument.parse`, `OrgFile.entries`, date/repeat expansion, and `OrgWriter`, with zero behavioral regressions against Emacs fixtures.

### 2.1 Parsing & `OrgFile.entries` Hot Path
* **`AgendaText.scan` & `DiarySexp.lineSexp` (`Records.kt:605–630`, `Diary.kt:141–156`):**
	* In `DiarySexp.lineSexp`: replace `LINE.matches(line)` + `indexOf('(')` with `when { line.startsWith("%%(") -> 2; line.startsWith("&%%(") -> 3; else -> return null }`.
	* Also fix escaped quotes in `lineSexp` (`Diary.kt:146–154`): when `quoted && c == '\\'`, advance `i++` and `continue` so `\"` does not toggle `quoted`.
	* In `AgendaText.scan`: after `lineSexp`, `continue` immediately if `text.indexOf('<') < 0`. Gate `RANGE` on `text.contains(">-")` and only call `rest.replace(RANGE, " ")` if at least one match was found. Gate `DiarySexp.STAMP` on `rest.contains("<%%(")` and only call `replace` if matched. Gate `Timestamp.ACTIVE` on `rest.indexOf('<') >= 0`. Lazily allocate `stamps`/`ranges`/`sexps` (returning `emptyList()` when empty) and pass `head.title` without `listOf(head.title) + ownLines`.
* **`OrgDocument.keywordValues` (`OrgDocument.kt:85–88`):**
	* Replace the per-call compiled regex + full-file scan (currently called 7× per `OrgFile`) with a single-pass lazy `Map<String, List<String>>` built by char scanning (`skip [ \t]`, check `#+`, find `:`, uppercase key, trim value). `keywordValues(name)` becomes O(1).
* **`AgendaText.ownLines` (`Records.kt:585–603`):**
	* Find first non-blank char `p` once per line. Outside a verbatim block, if `text[p]` is neither `'#'` nor `':'`, accept immediately (0 regexes). Match `#+BEGIN_` / `#+END_` via `regionMatches(..., ignoreCase = true)` without compiling a new `Regex` per block. Stream accepted lines directly into `AgendaText.scan` instead of building an intermediate `List<String>`.
* **`Section.of` (`OrgDocument.kt:231–271`, `Records.kt:353, 431`):**
	* Add `Section.of(lines: List<Line>, start: Int, end: Int)` and call it from `OrgFile.section(h)` using `h.end` (stops re-scanning lines for `headingLevel`).
	* Replace `PROPERTIES` and `END` regexes with trimmed `equals(":PROPERTIES:", ignoreCase = true)` / `equals(":END:", ignoreCase = true)`. Guard `PLANNING_LINE` and `DRAWER` with first-non-blank-char checks. Fast-fail `stampOf` when first non-blank char != `'<'`.
* **`Timestamp.parse` (`Timestamp.kt:239–276`, `59`):**
	* Fast-fail at top of `parse`: require `text.length >= 12`, `text[0]` in `'<'`/`'['`, matching closing delimiter at `text.last()`.
	* Parse `YYYY-MM-DD` directly from char indices `1..10` (no regex/substring).
	* Scan whitespace-delimited tokens by index and dispatch on first char (`'+'`/`'.'` -> repeater, `'-'` -> warning, digit -> time, letter at token 0 -> day name) instead of eagerly running `TIME` + `Repeater.parse` on every token. Avoid re-running `WARNING.matches` in `init` when constructed by `parse` (or keep a lightweight char validator).
* **`Anchor.counts`/`of` & `OrgFile.buildEntries` (`Anchor.kt:26–39, 56`, `Records.kt:374–433`):**
	* Retain `sectionText` per heading in an internal `AnchorTable` computed once so `Anchor.of` does not join every heading's section text a second time.
	* Parse `s.properties(lines)` once per heading in `buildEntries` and pass it into `buildEntry` (extracting `CATEGORY` from it instead of calling `s.property(lines, CATEGORY)` first).
	* Only allocate and insert `InheritedState` when `h.children.isNotEmpty()`, and reuse `ancestorTags` when `head.tags.isEmpty()`.
	* In `Anchor.locate` (`Anchor.kt:56`), use `doc.headings.binarySearchBy(anchor.lineIndex) { it.start }` and short-circuit the fallback scan after 2 matches.

### 2.2 Secondary `:org-core` Optimizations & Correctness Fixes
* **`Headline.parse` (`Records.kt:236–282`):** Replace `ConcurrentHashMap<List<String>, Regex>` lookup + backtracking `(.*?)??` regex with a cached keyword `Set<String>` on `OrgFile` + linear char scanner (count `*`, match keyword against `Set`, check `[#X]`, scan trailing `:tags:` from end).
* **`Planning.parse` (`Records.kt:320–328`):** Replace the 2 `LinkedHashMap`s + closure with 3 local variables.
* **`OrgFile.keepLast`, `Entry.allTags`, & `TodoKeywords` (`Records.kt:69, 161–174, 437, 527`):** Short-circuit `keepLast` for `size <= 1`; guard `ancestorTags.isEmpty()` in `buildEntry`; fast-path `Entry.allTags` when `inheritedTags.isEmpty()` or `tags.isEmpty()`; back `TodoKeywords.isDone`/`isOpen` with `HashSet`s.
* **`OrgDocument.parse`/`splitLines`/`render` (`OrgDocument.kt:47–134`):** Pass `startIndex = if (bom) 1 else 0` to `splitLines` (no full-file copy on BOM); pre-size `ArrayList<Line>`; use primitive `IntArray` stack in `init`; pre-size `StringBuilder(cap)` in `render()`.
* **`DiarySexp.dates` (`Diary.kt:36–126`):** Override `dates(from, to)` on `Anniversary` (loop `from.year..to.year`) and `FloatMatch` (loop candidate base months directly instead of day-by-day × 31 months). Update the Known Limits note below once done.
* **Hourly `Timestamp.repeatDates` & `"++"` `Buffer.nextRepeat` (`Timestamp.kt:178–183`, `OrgWriter.kt:580–596`):** Short-circuit `if (date.isAfter(to)) return emptyList()`; jump `k` to next day for `HOUR` in `repeatDates`; compute `k` in O(1) via `ChronoUnit.DAYS`/`HOURS.between` for `DAY`/`WEEK`/`HOUR` in `Buffer.nextRepeat` (keep stepping only for `MONTH`/`YEAR` to preserve Emacs month-end semantics).
* **`OrgWriter` (`OrgWriter.kt:100–189`):** In `update`, read `section(h).planning(lines)` & `headline(h).keyword` directly instead of calling `file.entry(h)`; make `asksNote` and `validateChanges` read-only without copying `lines` into `Buffer`; avoid rendering & re-parsing the whole file in same-file `refile`.
* **Correctness fixes:**
	* `Records.kt:365–366`: Change `settings.tagsExcludedFromInheritance` to `this.settings.tagsExcludedFromInheritance` in `fileArchived`.
	* `OrgWriter.kt:129–140`: Validate **all** `FieldChange.State` entries in order in `validateChanges`, not only `.lastOrNull()`.
* **Tests:** Add unit tests in `:org-core:test` for `Anniversary`/`FloatMatch` `dates()`, stale `++1h`/`++1d` `nextRepeat`, escaped `\"` in `lineSexp`, and multi-`FieldChange.State` validation. Existing Emacs fixture tests must pass unchanged.

---

## Phase 3 — `:app` I/O, State, Agenda, Filters, & Alarms

Goal: make saves/captures/refiles feel instant, speed up cold-start/resume walks, and cut Agenda/Filter/Alarm CPU & Binder IPC overhead.

### 3.1 SAF I/O & `AppModel` Write/Walk Pipeline (`Storage.kt`, `Walk.kt`, `AppModel.kt`, `Stores.kt`)
* **`Storage.kt:24–41, 67–74`:**
	* Change `write(uri: Uri, text: String, backupText: String? = null)` so callers (`AppModel.save`, `AppModel.refile`) pass the pre-write text they already read—eliminating 1–2 redundant SAF `read(uri)` calls per write.
	* Stream `read()` via `bufferedReader(Charsets.UTF_8).readText()` and `write()` via `OutputStreamWriter(BufferedOutputStream(out), Charsets.UTF_8)` instead of full-file `ByteArray` copies.
	* Filter dotfiles and non-`.org` files in `Storage.children()` before reading size/modified or allocating `Doc`/`Stamp`; sort in-place (`out.sortBy { it.path }`) in `Walk.kt:41`.
* **`AppModel.kt:85–120, 132–165, 191–200, 223–284`:**
	* **Fast incremental writes:** On `Saved.Done` in `save`/`capture`/same-file `refile` (and both files in cross-file `refile`), parse `result.text` once (`OrgFile.parse(path, result.text, s).also { it.entries }`), update `FileCache` in-place (querying only that document's `Stamp`, or marking its stamp dirty for the next resume walk), publish `loadedFlow`, and return `Saved.Done` immediately—**do not** run a full SAF tree `walkLocked()`. Skip `walkLocked()` completely when `body()` returns `Locked` or `Blocked`. Launch `Alarms.schedule()` asynchronously after returning `Saved.Done`.
	* **Parallel walks:** Parallelize changed-file reads/parses in `walkLocked()` with bounded concurrency (`Semaphore(4)` on `Dispatchers.IO` for SAF reads + `Dispatchers.Default` for `OrgFile.parse` + `.entries`).
	* **Coalesce `walk()`:** Replace unbounded queued coroutines on `busy` with a conflated trigger (`MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)`) consumed by one collector so at most one follow-up walk runs.
	* **`saveSettings()`:** Merge `saveSettings` and `setCaptureTarget` into one atomic `context.store.edit {}` in `Stores.kt`. If `settings` is unchanged, do not clear cache or walk; if `settings` changed, re-wrap existing cached `OrgDocument`s (`OrgFile(old.path, old.document, newSettings).also { it.entries }`) in memory instead of re-reading from SAF.
	* **Main-thread hygiene:** Move `contentResolver.takePersistableUriPermission` inside `viewModelScope.launch(Dispatchers.IO)` in `addFolder`/`replaceFolder`.
	* Narrow `NonCancellable` in `locked()` to the actual write + cache/alarm update (not waiting on `busy`).
* **`Stores.kt:27–96`:** Project raw preference key(s) and apply `.distinctUntilChanged()` before running `FilterCodec.read()` / `SettingsCodec.read()` so changing `theme` does not re-parse JSON/regexes.

### 3.2 Agenda, Filters, & Alarms (`Agenda.kt`, `Filters.kt`, `Alarms.kt`)
* **`Agenda.kt:43–126`:**
	* Fast-skip `!e.inAgenda` and entries with no planning stamps, active stamps, ranges, or sexps before calling `priority()` or allocating anything.
	* Replace the 3-pass `agendaDates()` -> `rowFor()` -> `stampOn()`/`sexps.text()` pattern with a single pass per entry that records per-date match metadata (scheduled/deadline flags, winning timed `Timestamp`, matching `DiarySexp`), eliminating per-entry `TreeSet` allocations and 2× redundant evaluation.
	* Hoist `DAY_ORDER` to `private val` on `Agenda.Companion` and sort each day's `ArrayList` in-place (`sortWith(DAY_ORDER)`). Do the same in `Agenda.of()`.
* **`Alarms.kt:63–85, 108–134, 166–175`:**
	* Replace the 366-day `e.agendaDates(today, today.plusDays(366))` expansion in `nextKeyed()` with direct earliest-timed-occurrence calculation over timed sources only (`scheduled`, `deadline`, `activeStamps`, same-day timed `ranges` with `start != null`), completely skipping untimed stamps, multi-day ranges, and diary sexps.
	* In `applyScheduleLocked()`: when `!force`, diff previous vs new alarms by `(id, atMillis, start, title)` so only removed/changed IDs are cancelled and only added/changed alarms are scheduled. Cancel with `FLAG_NO_CREATE or FLAG_IMMUTABLE` (calling `am.cancel(pi); pi.cancel()` if non-null) instead of `FLAG_UPDATE_CURRENT`. Include `zone.id` (or epoch millis) in the persisted comparison string so timezone changes always reschedule.
* **`Filters.kt:57–109`:**
	* Replace `e.allTags` checks with zero-alloc checks on `e.tags` and `e.inheritedTags` (and `e.tags.lastOrNull() ?: e.inheritedTags.lastOrNull()` for `byTag`).
	* Rewrite `stuck()` as a single O(N) pass over `file.entries` checking `e.state in ACTIVE` (`setOf("NEXT", "WAITING")`) while `entries[j].level > entries[i].level`—eliminating O(H²) `doc.headings` lookups, raw-line regexes, and fixing the bug where custom `#+TODO:` files falsely matched literal `NEXT`/`WAITING` in titles.
	* Hoist `byTag` comparator and sort `ArrayList` in-place.
* **Tests:** Add/update JUnit 4 tests in `AgendaTest`, `AlarmsTest`, `FiltersTest` (including `stuck()` with custom `#+TODO:` keywords), and `WalkTest`.

---

## Phase 4 — Compose UI Performance & Correctness Fixes

Goal: eliminate jank on Month/Week swipes and typing, fix rotation state loss, and resolve the remaining UI/layout bugs.

### 4.1 Off-Main-Thread Agenda/Filter Projection & Calendar Layout (`Zoom.kt`, `MainActivity.kt`, `CalendarLayout.kt`)
* **Async projection (`Zoom.kt:181–195`, `MainActivity.kt:306`):**
	* Move `Agenda.of`/`Agenda.days` in `Zoom.kt` and `filter.blocks.map { Filters.rows(...) }` in `FilterView` off the Main thread using `produceState(initialValue = ..., keys...) { value = withContext(Dispatchers.Default) { ... } }` (keeping the previous value visible until ready so swipes don't flash blank).
* **Replace `BoxWithConstraints` loops with custom `Layout` (`Zoom.kt:291–355, 441–498`):**
	* Replace the 7 day-column `BoxWithConstraints` + 1 `WeekBand` `BoxWithConstraints` in Week view and the 5–6 week-row `BoxWithConstraints` in Month view with custom `Layout` composables that measure and place timed blocks and span bars directly in the layout phase (zero subcomposition).
	* Draw the 24 horizontal hour lines and 7 vertical dividers once in a single `drawBehind` on the parent `Row` (31 `drawLine` calls instead of 175).
	* In `WeekBand`, replace `rememberCenteredScrollState()` on the 7 tiny untimed day columns with plain `rememberScrollState()`.
	* Hoist `HOUR_LABELS = List(24) { "%02d:00".format(it) }`, `CardShape = RoundedCornerShape(4.dp)`, `PillShape = RoundedCornerShape(50)`, and `Bar` `TextStyle`; wrap `days.chunked(7)` and `days.single().rows.filter { untimed(it) }` in `remember(days)`. Remove unused `ChronoUnit` import and `POINT_MINUTES` constant.
* **`CalendarLayout.kt:23–67`:**
	* Fix cross-folder span collision: key `seen` by a private `data class SpanKey(val file: OrgFile, val line: Int, val range: TimestampRange)` (using `OrgFile` reference identity instead of `row.file.path`).
	* Use a primitive `IntArray` + `laneCount` in `spanLanes()`/`timedLanes()` and avoid computing `row.time!!.toSecondOfDay() / 60` twice. Add a cross-folder collision test in `CalendarLayoutTest`.

### 4.2 `LazyColumn`, Theme, & Recomposition Hygiene (`MainActivity.kt`, `Outline.kt`, `SettingsScreen.kt`)
* **`MainActivity.kt`:**
	* Add `contentType` to `AgendaList` (`"header"`/`"row"`) and `FilterView` (`{ it::class }`); key `FilterView` rows by entry identity rather than positional index `n`.
	* Wrap `dynamicDarkColorScheme`/`dynamicLightColorScheme` in `remember(dark, context)` (`lines 88–92`).
	* In `AgendaLine` (`lines 266–301`): hoist `RowShape = RoundedCornerShape(4.dp)`, pass/provide `dark` or `todoInk`/`doneInk` without calling `colors.surface.luminance()` per row, and `remember` formatted tag/time strings.
	* Build `uriByFile = remember(loaded) { IdentityHashMap<OrgFile, Uri>(...) }` for O(1) taps; compute `findTarget(model)` when opening capture rather than inside composition (`line 223`); remove unreachable `Route.Settings` branch (`line 216`).
* **`Outline.kt`:**
	* **Fix broken `reveal` scroll (`lines 77–82`):** Replace `val openSnapshot = open.toMap()` with `val lines by remember(loaded, bodies) { derivedStateOf { ... } }` reading `open` directly, and scroll only after `lines` reflects `open.putAll(pathTo(reveal))` (e.g., `snapshotFlow { lines.indexOfFirst { it.key == revealKey } }.first { it >= 0 }` inside `LaunchedEffect(reveal, loaded)`).
	* Add `contentType = { it::class }` to `items(...)`; precompute `fileKey`, `headingKey`, `displayTitle`, and `trimmedBody` on `Line`; cap visual indent at `16 * minOf(line.entry.level, 6)`.
* **`SettingsScreen.kt`:**
	* Hoist `THEME_LABELS`/`THEME_OPTIONS` and `LOG_LABELS`/`LOG_OPTIONS` to top-level `private val` constants (stops breaking Strong Skipping on all 5 `Choice` composables on every keystroke).
	* Split into section composables (or `LazyColumn`) so typing in one field doesn't recompose all 19 fields. Remove unused `DocumentsContract` import (`line 4`).

### 4.3 Rotation State Preservation & Form Bugs (`MainActivity.kt`, `Sheet.kt`, `FilterEditor.kt`)
* **`Sheet.kt` & `MainActivity.kt:110–111`:**
	* Preserve open `EntrySheet` state (`editing` / `capturing`, `original`, `form`, `place`, `refiling`) across device rotation—either by holding the active sheet draft in `AppModel` (simplest & cleanest, survives configuration changes automatically) or via `rememberSaveable` + custom `Saver`.
	* Fix `remember` key mismatch (`Sheet.kt:138–141`): ensure `editing`, `original`, and `place` stay in sync with `subject`/`target`.
	* Split Title, Body, Planning, Tags, and Event sections into smaller composables so typing doesn't recompose the entire sheet; `remember(at) { where(at) }`; hoist `EventFields` `REPEAT_UNITS`/`REPEAT_UNIT_LABELS`.
* **`FilterEditor.kt:85–108, 142–183`:**
	* Preserve `drafts` across rotation (via `AppModel` or `rememberSaveable` with `FilterCodec`) so rotating does not wipe edits or desync `opened`.
	* Validate duplicate saved filter names in `onSave` (`trimmed.map { it.name }.distinct().size != trimmed.size`), since `Route.Filter` resolves by `name` alone.
	* Extract a `BlockCard` composable (with `key`) so typing in one block doesn't recompose every block card.

---

## Known limits of org-core & app

Each is marked in a code comment, w/ its upgrade path.

* Agenda: an active stamp inside inline verbatim or code (`=...=`, `~...~`) still counts.
* Diary sexps are read inside `<%%(...)>` & on a line that starts w/ `%%(`; only six forms are read (`diary-anniversary`, `diary-block`, `diary-cyclic`, `diary-date`, `diary-float`, `org-anniversary`). `diary-block` & `diary-cyclic` use closed-form date generation; `diary-date` tests one day at a time (`diary-anniversary` & `diary-float` gain closed-form/month-level generation in Phase 2). A sexp line's text shows whole where Org splits it at `; `, & a blank one shows the heading.
* The `LOG_INTO_DRAWER` & `LOGGING` properties are not read; the settings & `#+STARTUP:` govern logging.
* A checkbox inside a block still blocks a done state; a `#+KEY:` line inside a block still counts as a setting.
* A `:CATEGORY:` in a drawer above the first heading, or set by `#+PROPERTY:`, is not read.
* One save that changes the state & a date logs two notes, as two Emacs commands would; Org keeps only the last note set up within one command.
* SAF writes truncate in place (`"wt"`) & sync the file descriptor, keeping a best-effort pre-write backup in app-private cache until sync succeeds.
* Alarms schedule up to `Alarms.MAX_ALARMS` (450) upcoming entries within `WINDOW_DAYS` (366 days), caching the scheduled set for fast reboot/time-change recovery.
