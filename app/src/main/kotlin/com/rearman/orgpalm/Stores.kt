package com.rearman.orgpalm

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.rearman.orgpalm.org.KeywordLog
import com.rearman.orgpalm.org.LogMode
import com.rearman.orgpalm.org.OrgSettings
import com.rearman.orgpalm.org.Position
import com.rearman.orgpalm.org.TodoSequence
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.store by preferencesDataStore("org-palm")

// The stored Emacs settings & the picked folders. The settings are seeded w/ OrgSettings.STARTING on
// the first start; every parse reads them.
class Stores(private val context: Context) {
	val settings: Flow<OrgSettings> = context.store.data
		.distinctUntilChanged { a, b -> SettingsCodec.same(a, b) }
		.map { SettingsCodec.read(it) }

	val folders: Flow<List<Folder>> = context.store.data
		.map { it[FOLDERS] }
		.distinctUntilChanged()
		.map { set ->
			(set ?: emptySet())
				.filter { it.length >= 2 }
				.map { Folder(it.substring(2), it.startsWith(RECURSIVE)) }
				.sortedBy { it.uri }
		}

	suspend fun seed() {
		context.store.edit { if (it[SettingsCodec.TODO_KEYWORDS] == null) SettingsCodec.write(it, OrgSettings.STARTING) }
	}

	// Adds a folder, flat, or keeps the one already there.
	suspend fun addFolder(uri: String) {
		context.store.edit { p ->
			val set = (p[FOLDERS] ?: emptySet()).filter { it.length >= 2 }.toSet()
			if (set.none { it.substring(2) == uri }) p[FOLDERS] = set + (FLAT + uri)
		}
	}

	suspend fun removeFolder(uri: String) {
		context.store.edit { p -> p[FOLDERS] = (p[FOLDERS] ?: emptySet()).filter { it.length >= 2 && it.substring(2) != uri }.toSet() }
	}

	// Puts [new] in the place of [old] w/ its mark, or drops [old] when [new] is listed already.
	suspend fun replaceFolder(old: String, new: String) {
		context.store.edit { p ->
			val set = (p[FOLDERS] ?: emptySet()).filter { it.length >= 2 }
			val mark = set.firstOrNull { it.substring(2) == old }?.take(2) ?: FLAT
			val rest = set.filter { it.substring(2) != old }
			p[FOLDERS] = (if (rest.any { it.substring(2) == new }) rest else rest + (mark + new)).toSet()
		}
	}

	suspend fun setRecursive(uri: String, recursive: Boolean) {
		context.store.edit { p ->
			p[FOLDERS] = (p[FOLDERS] ?: emptySet())
				.filter { it.length >= 2 }
				.map { if (it.substring(2) == uri) (if (recursive) RECURSIVE else FLAT) + uri else it }
				.toSet()
		}
	}

	suspend fun saveSettings(settings: OrgSettings, target: CaptureTarget) {
		context.store.edit {
			SettingsCodec.write(it, settings)
			it[CAPTURE_FILE] = target.file
			it[CAPTURE_HEADING] = target.heading.joinToString("\n")
		}
	}

	val captureTarget: Flow<CaptureTarget> = context.store.data
		.map { it[CAPTURE_FILE] to it[CAPTURE_HEADING] }
		.distinctUntilChanged()
		.map { (file, heading) ->
			CaptureTarget(file ?: CaptureTarget().file, heading?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList())
		}

	// The saved agenda filters, the starting set until the user saves others.
	val filters: Flow<List<SavedFilter>> = context.store.data
		.map { it[FILTERS] }
		.distinctUntilChanged()
		.map { raw -> raw?.let { runCatching { FilterCodec.read(it) }.getOrNull() } ?: Filters.STARTING }

	suspend fun saveFilters(filters: List<SavedFilter>) {
		context.store.edit { it[FILTERS] = FilterCodec.write(filters) }
	}

	// The app's light or dark look, the phone's until the user picks one.
	val theme: Flow<Theme> = context.store.data
		.map { it[THEME] }
		.distinctUntilChanged()
		.map { raw -> raw?.let { runCatching { Theme.valueOf(it) }.getOrNull() } ?: Theme.SYSTEM }

	suspend fun setTheme(theme: Theme) {
		context.store.edit { it[THEME] = theme.name }
	}

	private companion object {
		val THEME = stringPreferencesKey("theme")
		val FILTERS = stringPreferencesKey("filters")
		val CAPTURE_FILE = stringPreferencesKey("capture_file")
		val CAPTURE_HEADING = stringPreferencesKey("capture_heading")

		// Each folder is stored as its mark & its tree URI.
		val FOLDERS = stringSetPreferencesKey("folders")
		const val FLAT = "F "
		const val RECURSIVE = "R "
	}
}

enum class Theme { SYSTEM, LIGHT, DARK }

// The default place of a new entry (DESIGN.md section 3, Capture & refile): a file by its path below
// its folder, & a heading by its outline path & title, or the top level of the file for none. It starts
// at inbox.org w/o a heading, as the user's capture templates target it.
data class CaptureTarget(val file: String = "inbox.org", val heading: List<String> = emptyList())

// OrgSettings to & from the stored preferences, one key per field. A key not stored reads as the
// starting value.
object SettingsCodec {
	val TODO_KEYWORDS = stringPreferencesKey("todo_keywords")
	private val TAGS_COLUMN = intPreferencesKey("tags_column")
	private val PRIORITY_HIGHEST = intPreferencesKey("priority_highest")
	private val PRIORITY_LOWEST = intPreferencesKey("priority_lowest")
	private val PRIORITY_DEFAULT = intPreferencesKey("priority_default")
	private val TAGS_EXCLUDED = stringSetPreferencesKey("tags_excluded_from_inheritance")
	private val LOG_DONE = stringPreferencesKey("log_done")
	private val LOG_REPEAT = stringPreferencesKey("log_repeat")
	private val LOG_RESCHEDULE = stringPreferencesKey("log_reschedule")
	private val LOG_REDEADLINE = stringPreferencesKey("log_redeadline")
	// The drawer's name; an empty value stands for none.
	private val LOG_INTO_DRAWER = stringPreferencesKey("log_into_drawer")
	private val LOG_NOTES_AFTER_DRAWERS = booleanPreferencesKey("log_notes_after_drawers")
	private val REFILE_POSITION = stringPreferencesKey("refile_position")
	private val CAPTURE_POSITION = stringPreferencesKey("capture_position")
	private val ENFORCE_TODO = booleanPreferencesKey("enforce_todo_dependencies")
	private val ENFORCE_CHECKBOX = booleanPreferencesKey("enforce_checkbox_dependencies")
	private val DEADLINE_WARNING_DAYS = intPreferencesKey("deadline_warning_days")

	private val ALL_KEYS: Array<Preferences.Key<*>> = arrayOf(
		TODO_KEYWORDS,
		TAGS_COLUMN,
		PRIORITY_HIGHEST,
		PRIORITY_LOWEST,
		PRIORITY_DEFAULT,
		TAGS_EXCLUDED,
		LOG_DONE,
		LOG_REPEAT,
		LOG_RESCHEDULE,
		LOG_REDEADLINE,
		LOG_INTO_DRAWER,
		LOG_NOTES_AFTER_DRAWERS,
		REFILE_POSITION,
		CAPTURE_POSITION,
		ENFORCE_TODO,
		ENFORCE_CHECKBOX,
		DEADLINE_WARNING_DAYS,
	)

	fun same(a: Preferences, b: Preferences): Boolean {
		for (k in ALL_KEYS) {
			if (a[k] != b[k]) return false
		}
		return true
	}

	fun read(p: Preferences): OrgSettings {
		val s = OrgSettings.STARTING
		fun logMode(key: Preferences.Key<String>, fallback: LogMode): LogMode =
			p[key]?.let { runCatching { LogMode.valueOf(it) }.getOrNull() } ?: fallback
		fun position(key: Preferences.Key<String>, fallback: Position): Position =
			p[key]?.let { runCatching { Position.valueOf(it) }.getOrNull() } ?: fallback
		return OrgSettings(
			todoKeywords = p[TODO_KEYWORDS]?.let { keywords(it) } ?: s.todoKeywords,
			tagsColumn = p[TAGS_COLUMN] ?: s.tagsColumn,
			priorityHighest = p[PRIORITY_HIGHEST] ?: s.priorityHighest,
			priorityLowest = p[PRIORITY_LOWEST] ?: s.priorityLowest,
			priorityDefault = p[PRIORITY_DEFAULT] ?: s.priorityDefault,
			tagsExcludedFromInheritance = p[TAGS_EXCLUDED] ?: s.tagsExcludedFromInheritance,
			logDone = logMode(LOG_DONE, s.logDone),
			logRepeat = logMode(LOG_REPEAT, s.logRepeat),
			logReschedule = logMode(LOG_RESCHEDULE, s.logReschedule),
			logRedeadline = logMode(LOG_REDEADLINE, s.logRedeadline),
			logIntoDrawer = if (LOG_INTO_DRAWER in p) p[LOG_INTO_DRAWER]?.ifEmpty { null } else s.logIntoDrawer,
			logNotesAfterDrawers = p[LOG_NOTES_AFTER_DRAWERS] ?: s.logNotesAfterDrawers,
			refilePosition = position(REFILE_POSITION, s.refilePosition),
			capturePosition = position(CAPTURE_POSITION, s.capturePosition),
			enforceTodoDependencies = p[ENFORCE_TODO] ?: s.enforceTodoDependencies,
			enforceCheckboxDependencies = p[ENFORCE_CHECKBOX] ?: s.enforceCheckboxDependencies,
			deadlineWarningDays = p[DEADLINE_WARNING_DAYS] ?: s.deadlineWarningDays,
		)
	}

	fun write(p: MutablePreferences, s: OrgSettings) {
		p[TODO_KEYWORDS] = keywordsText(s.todoKeywords)
		p[TAGS_COLUMN] = s.tagsColumn
		p[PRIORITY_HIGHEST] = s.priorityHighest
		p[PRIORITY_LOWEST] = s.priorityLowest
		p[PRIORITY_DEFAULT] = s.priorityDefault
		p[TAGS_EXCLUDED] = s.tagsExcludedFromInheritance
		p[LOG_DONE] = s.logDone.name
		p[LOG_REPEAT] = s.logRepeat.name
		p[LOG_RESCHEDULE] = s.logReschedule.name
		p[LOG_REDEADLINE] = s.logRedeadline.name
		p[LOG_INTO_DRAWER] = s.logIntoDrawer ?: ""
		p[LOG_NOTES_AFTER_DRAWERS] = s.logNotesAfterDrawers
		p[REFILE_POSITION] = s.refilePosition.name
		p[CAPTURE_POSITION] = s.capturePosition.name
		p[ENFORCE_TODO] = s.enforceTodoDependencies
		p[ENFORCE_CHECKBOX] = s.enforceCheckboxDependencies
		p[DEADLINE_WARNING_DAYS] = s.deadlineWarningDays
	}

	// The sequences as the lines of a file would set them, one #+TODO: or #+TYP_TODO: line each, w/ the
	// log marks of each keyword & a "|" before the done ones. A fast-access key is not kept, since
	// TodoSequence drops it.
	fun keywordsText(sequences: List<TodoSequence>): String = sequences.joinToString("\n") { s ->
		val word = { name: String -> name + (s.logs[name]?.let { marks(it) } ?: "") }
		val open = s.names.filter { it !in s.done }.map(word)
		val done = s.done.map(word)
		(if (s.type) TYP_TODO else TODO) + (open + "|" + done).joinToString(" ")
	}

	fun keywords(text: String): List<TodoSequence> = text.lines().filter { it.isNotBlank() }.map {
		if (it.startsWith(TYP_TODO)) TodoSequence.parse(it.removePrefix(TYP_TODO), true) else TodoSequence.parse(it.removePrefix(TODO))
	}

	private const val TODO = "#+TODO: "
	private const val TYP_TODO = "#+TYP_TODO: "

	private fun mark(mode: LogMode): String = when (mode) {
		LogMode.NONE -> ""
		LogMode.TIME -> "!"
		LogMode.NOTE -> "@"
	}

	private fun marks(log: KeywordLog): String =
		"(" + mark(log.enter) + (if (log.leave != LogMode.NONE) "/" + mark(log.leave) else "") + ")"
}

// The saved filters to & from JSON, w/ the platform's org.json.
object FilterCodec {
	fun write(filters: List<SavedFilter>): String = JSONArray(
		filters.map { f ->
			JSONObject()
				.put("name", f.name)
				.put(
					"blocks",
					JSONArray(
						f.blocks.map { b ->
							JSONObject()
								.put("header", b.header)
								.put("span", b.span)
								.put("states", JSONArray(b.states.toList()))
								.put("tags", JSONArray(b.tags.toList()))
								.put("categories", JSONArray(b.categories.toList()))
								.put("stuck", b.stuck)
								.put("allTodo", b.allTodo)
								.put("byTag", b.byTag)
						},
					),
				)
		},
	).toString()

	fun read(text: String): List<SavedFilter> {
		val array = JSONArray(text)
		return (0 until array.length()).mapNotNull { i ->
			runCatching {
				val f = array.getJSONObject(i)
				val name = f.optString("name", "").trim()
				if (name.isEmpty()) return@mapNotNull null
				val blocks = f.optJSONArray("blocks") ?: JSONArray()
				SavedFilter(
					name,
					(0 until blocks.length()).mapNotNull { j ->
						runCatching {
							val b = blocks.getJSONObject(j)
							Block(
								header = b.optString("header", ""),
								span = b.optLong("span", 0L),
								states = strings(b.optJSONArray("states")),
								tags = strings(b.optJSONArray("tags")),
								categories = strings(b.optJSONArray("categories")),
								stuck = b.optBoolean("stuck", false),
								allTodo = b.optBoolean("allTodo", false),
								byTag = b.optBoolean("byTag", false),
							)
						}.getOrNull()
					},
				)
			}.getOrNull()
		}
	}

	private fun strings(a: JSONArray?): Set<String> =
		if (a == null) emptySet() else (0 until a.length()).mapNotNull { if (a.isNull(it)) null else a.optString(it) }.toSet()
}
