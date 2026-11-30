package com.rearman.orgpalm

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rearman.orgpalm.org.LogMode
import com.rearman.orgpalm.org.OrgSettings
import com.rearman.orgpalm.org.Position
import com.rearman.orgpalm.org.Priorities

private val THEME_ITEMS = listOf(Theme.SYSTEM to "System", Theme.LIGHT to "Light", Theme.DARK to "Dark")
private val LOG_ITEMS = listOf(LogMode.NONE to "nil", LogMode.TIME to "time", LogMode.NOTE to "note")

// The settings page (PLAN.md phase 4): a row per Emacs variable of DESIGN.md section 3, the capture
// target, & the folders w/ their subfolder switches. Save stores the settings & reads every file again
// under them; a field that does not read as its type keeps its stored value.
@Composable
fun SettingsScreen(model: AppModel, folders: List<Folder>, onAddFolder: () -> Unit, onMessage: (String) -> Unit = {}) {
	val loadedSettings by model.settings.collectAsStateWithLifecycle()
	val loadedTarget by model.captureTarget.collectAsStateWithLifecycle()
	val s = loadedSettings ?: return
	val stored = loadedTarget ?: return
	var keywords by rememberSaveable(s) { mutableStateOf(SettingsCodec.keywordsText(s.todoKeywords)) }
	var tagsColumn by rememberSaveable(s) { mutableStateOf(s.tagsColumn.toString()) }
	var excluded by rememberSaveable(s) { mutableStateOf(s.tagsExcludedFromInheritance.joinToString(" ")) }
	var logDone by rememberSaveable(s) { mutableStateOf(s.logDone) }
	var logRepeat by rememberSaveable(s) { mutableStateOf(s.logRepeat) }
	var logReschedule by rememberSaveable(s) { mutableStateOf(s.logReschedule) }
	var logRedeadline by rememberSaveable(s) { mutableStateOf(s.logRedeadline) }
	var drawer by rememberSaveable(s) { mutableStateOf(s.logIntoDrawer ?: "") }
	var afterDrawers by rememberSaveable(s) { mutableStateOf(s.logNotesAfterDrawers) }
	var refile by rememberSaveable(s) { mutableStateOf(s.refilePosition) }
	var capture by rememberSaveable(s) { mutableStateOf(s.capturePosition) }
	var enforceTodo by rememberSaveable(s) { mutableStateOf(s.enforceTodoDependencies) }
	var enforceBoxes by rememberSaveable(s) { mutableStateOf(s.enforceCheckboxDependencies) }
	var highest by rememberSaveable(s) { mutableStateOf(Priorities.text(s.priorityHighest) ?: "") }
	var lowest by rememberSaveable(s) { mutableStateOf(Priorities.text(s.priorityLowest) ?: "") }
	var default by rememberSaveable(s) { mutableStateOf(Priorities.text(s.priorityDefault) ?: "") }
	var warningDays by rememberSaveable(s) { mutableStateOf(s.deadlineWarningDays.toString()) }
	var targetFile by rememberSaveable(stored) { mutableStateOf(stored.file) }
	var targetHeading by rememberSaveable(stored) { mutableStateOf(stored.heading) }
	var validationError by remember { mutableStateOf<String?>(null) }
	var picking by remember { mutableStateOf(false) }
	// The folder whose Change opened the picker, which the picked folder replaces.
	// Kept by its URI in saved state, as the picker may recreate the activity.
	var changing by rememberSaveable { mutableStateOf<String?>(null) }
	val change = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
		val old = folders.firstOrNull { it.uri == changing }
		changing = null
		if (uri != null && old != null) model.replaceFolder(old, uri)
	}
	// The folder whose Remove awaits confirmation.
	var removing by remember { mutableStateOf<Folder?>(null) }

	val theme by model.theme.collectAsStateWithLifecycle()

	Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
		Column(
			Modifier
				.widthIn(max = 600.dp)
				.fillMaxWidth()
				.verticalScroll(rememberScrollState())
				.imePadding()
				.padding(16.dp),
			verticalArrangement = Arrangement.spacedBy(8.dp),
		) {
			FoldersSection(
				folders = folders,
				onToggleRecursive = { f, r -> model.setRecursive(f, r) },
				onChange = { f -> changing = f.uri; change.launch(Uri.parse(f.uri)) },
				onRemove = { removing = it },
				onAddFolder = onAddFolder,
			)
			HorizontalDivider()

			ThemeSection(theme) { model.setTheme(it) }
			HorizontalDivider()

			CaptureSection(
				targetFile = targetFile,
				onTargetFile = { targetFile = it },
				targetHeading = targetHeading,
				onPickHeading = { picking = true },
				captureFirst = capture == Position.FIRST,
				onCaptureFirst = { capture = if (it) Position.FIRST else Position.LAST },
			)
			HorizontalDivider()

			SectionHeading("Emacs settings")
			EmacsKeywordsAndTagsSection(
				keywords = keywords,
				onKeywords = { keywords = it },
				tagsColumn = tagsColumn,
				onTagsColumn = { tagsColumn = it },
				excluded = excluded,
				onExcluded = { excluded = it },
			)
			EmacsLoggingSection(
				logDone = logDone,
				onLogDone = { logDone = it },
				logRepeat = logRepeat,
				onLogRepeat = { logRepeat = it },
				logReschedule = logReschedule,
				onLogReschedule = { logReschedule = it },
				logRedeadline = logRedeadline,
				onLogRedeadline = { logRedeadline = it },
				drawer = drawer,
				onDrawer = { drawer = it },
				afterDrawers = afterDrawers,
				onAfterDrawers = { afterDrawers = it },
			)
			EmacsBehaviorSection(
				refileFirst = refile == Position.FIRST,
				onRefileFirst = { refile = if (it) Position.FIRST else Position.LAST },
				enforceTodo = enforceTodo,
				onEnforceTodo = { enforceTodo = it },
				enforceBoxes = enforceBoxes,
				onEnforceBoxes = { enforceBoxes = it },
			)
			EmacsPrioritiesSection(
				highest = highest,
				onHighest = { highest = it },
				lowest = lowest,
				onLowest = { lowest = it },
				default = default,
				onDefault = { default = it },
				warningDays = warningDays,
				onWarningDays = { warningDays = it },
			)

			validationError?.let {
				Surface(
					color = MaterialTheme.colorScheme.errorContainer,
					contentColor = MaterialTheme.colorScheme.onErrorContainer,
					shape = MaterialTheme.shapes.small,
					modifier = Modifier.fillMaxWidth(),
				) {
					Text(it, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
				}
			}
			Button(onClick = {
				val parsedKeywords = SettingsCodec.keywords(keywords).filter { it.names.isNotEmpty() }
				val parsedTagsCol = tagsColumn.trim().toIntOrNull()
				val parsedHighest = priority(highest)
				val parsedLowest = priority(lowest)
				val parsedDefault = priority(default)
				val parsedWarn = warningDays.trim().toIntOrNull()
				val invalid = listOfNotNull(
					"org-todo-keywords".takeIf { parsedKeywords.isEmpty() },
					"org-tags-column".takeIf { parsedTagsCol == null },
					"Highest priority".takeIf { parsedHighest == null },
					"Lowest priority".takeIf { parsedLowest == null },
					"Default priority".takeIf { parsedDefault == null },
					"org-deadline-warning-days".takeIf { parsedWarn == null },
				)
				if (invalid.isNotEmpty()) {
					validationError = "Invalid: ${invalid.joinToString(", ")}"
					return@Button
				}
				validationError = null
				val next = OrgSettings(
					todoKeywords = parsedKeywords,
					tagsColumn = parsedTagsCol!!,
					priorityHighest = parsedHighest!!,
					priorityLowest = parsedLowest!!,
					priorityDefault = parsedDefault!!,
					tagsExcludedFromInheritance = excluded.split(' ', '\t').filter { it.isNotEmpty() }.toSet(),
					logDone = logDone,
					logRepeat = logRepeat,
					logReschedule = logReschedule,
					logRedeadline = logRedeadline,
					logIntoDrawer = drawer.trim().ifEmpty { null },
					logNotesAfterDrawers = afterDrawers,
					refilePosition = refile,
					capturePosition = capture,
					enforceTodoDependencies = enforceTodo,
					enforceCheckboxDependencies = enforceBoxes,
					deadlineWarningDays = parsedWarn!!,
				)
				model.saveSettings(next, CaptureTarget(targetFile.trim().ifEmpty { stored.file }, targetHeading))
				onMessage("Settings saved.")
			}) { Text("Save settings") }
		}
	}

	removing?.let { f ->
		AlertDialog(
			onDismissRequest = { removing = null },
			confirmButton = {
				TextButton(
					onClick = {
						model.removeFolder(f)
						removing = null
					},
					colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
				) { Text("Remove") }
			},
			dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
			title = { Text("Remove folder?") },
			text = { Text("${f.displayName()} leaves the list. Its files stay on the phone.") },
		)
	}

	if (picking) {
		PlacePicker(model, onCreate = false, onDismiss = { picking = false }) {
			targetFile = it.file.path
			targetHeading = it.headingPath()
			picking = false
		}
	}
}

// A priority as Org's value: a number, else the code of one letter A to Z.
private fun priority(text: String): Int? {
	val t = text.trim()
	return t.toIntOrNull() ?: t.singleOrNull()?.takeIf { it in 'A'..'Z' }?.code
}

@Composable
private fun SectionHeading(text: String) {
	Text(
		text,
		Modifier.semantics { heading() },
		style = MaterialTheme.typography.titleMedium,
		color = MaterialTheme.colorScheme.primary,
	)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <T> ConnectedChoiceGroup(
	options: List<Pair<T, String>>,
	selected: T,
	onSelect: (T) -> Unit,
	modifier: Modifier = Modifier,
) {
	Row(
		modifier = modifier,
		horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
	) {
		options.forEachIndexed { index, (value, label) ->
			ToggleButton(
				checked = value == selected,
				onCheckedChange = { checked -> if (checked) onSelect(value) },
				modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
				shapes = when (index) {
					0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
					options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
					else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
				},
				contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
			) {
				Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
			}
		}
	}
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
	Row(
		Modifier
			.fillMaxWidth()
			.heightIn(min = 48.dp)
			.toggleable(value = value, role = Role.Switch, onValueChange = onChange),
		verticalAlignment = Alignment.CenterVertically,
	) {
		Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
		Switch(checked = value, onCheckedChange = null)
	}
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit) {
	OutlinedTextField(
		value,
		onChange,
		Modifier.fillMaxWidth(),
		label = { Text(label) },
		singleLine = true,
		keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
	)
}

// A log variable's value as Emacs names it: nil, time, or note.
@Composable
private fun Log(label: String, value: LogMode, onChange: (LogMode) -> Unit) {
	Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
		Text(label, style = MaterialTheme.typography.bodyMedium)
		ConnectedChoiceGroup(LOG_ITEMS, value, onChange, Modifier.fillMaxWidth())
	}
}

@Composable
private fun FoldersSection(
	folders: List<Folder>,
	onToggleRecursive: (Folder, Boolean) -> Unit,
	onChange: (Folder) -> Unit,
	onRemove: (Folder) -> Unit,
	onAddFolder: () -> Unit,
) {
	SectionHeading("Folders")
	for (f in folders) {
		Row(
			Modifier
				.fillMaxWidth()
				.heightIn(min = 48.dp)
				.toggleable(value = f.recursive, role = Role.Switch, onValueChange = { onToggleRecursive(f, it) }),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Text(f.displayName(), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
			Text("Subfolders", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
			Spacer(Modifier.width(8.dp))
			Switch(checked = f.recursive, onCheckedChange = null)
		}
		Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
			TextButton(onClick = { onChange(f) }) { Text("Change") }
			TextButton(
				onClick = { onRemove(f) },
				colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
			) { Text("Remove") }
		}
	}
	OutlinedButton(onClick = onAddFolder) { Text("Add folder") }
}

@Composable
private fun ThemeSection(theme: Theme, onSetTheme: (Theme) -> Unit) {
	// The theme applies at once, as the folder switches do, w/o Save.
	SectionHeading("Theme")
	ConnectedChoiceGroup(THEME_ITEMS, theme, onSetTheme, Modifier.fillMaxWidth())
}

@Composable
private fun CaptureSection(
	targetFile: String,
	onTargetFile: (String) -> Unit,
	targetHeading: List<String>,
	onPickHeading: () -> Unit,
	captureFirst: Boolean,
	onCaptureFirst: (Boolean) -> Unit,
) {
	SectionHeading("Capture")
	OutlinedTextField(targetFile, onTargetFile, Modifier.fillMaxWidth(), label = { Text("Capture file") }, singleLine = true)
	Row(verticalAlignment = Alignment.CenterVertically) {
		Text("Heading: ${targetHeading.joinToString(" / ").ifEmpty { "top level" }}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
		OutlinedButton(onClick = onPickHeading) { Text("Pick") }
	}
	Toggle("Capture goes first (:prepend)", captureFirst, onCaptureFirst)
}

@Composable
private fun EmacsKeywordsAndTagsSection(
	keywords: String,
	onKeywords: (String) -> Unit,
	tagsColumn: String,
	onTagsColumn: (String) -> Unit,
	excluded: String,
	onExcluded: (String) -> Unit,
) {
	OutlinedTextField(keywords, onKeywords, Modifier.fillMaxWidth(), label = { Text("org-todo-keywords, as #+TODO: lines") })
	NumberField("org-tags-column", tagsColumn, onTagsColumn)
	OutlinedTextField(excluded, onExcluded, Modifier.fillMaxWidth(), label = { Text("org-tags-exclude-from-inheritance") }, singleLine = true)
}

@Composable
private fun EmacsLoggingSection(
	logDone: LogMode,
	onLogDone: (LogMode) -> Unit,
	logRepeat: LogMode,
	onLogRepeat: (LogMode) -> Unit,
	logReschedule: LogMode,
	onLogReschedule: (LogMode) -> Unit,
	logRedeadline: LogMode,
	onLogRedeadline: (LogMode) -> Unit,
	drawer: String,
	onDrawer: (String) -> Unit,
	afterDrawers: Boolean,
	onAfterDrawers: (Boolean) -> Unit,
) {
	Log("org-log-done", logDone, onLogDone)
	Log("org-log-repeat", logRepeat, onLogRepeat)
	Log("org-log-reschedule", logReschedule, onLogReschedule)
	Log("org-log-redeadline", logRedeadline, onLogRedeadline)
	OutlinedTextField(drawer, onDrawer, Modifier.fillMaxWidth(), label = { Text("org-log-into-drawer (empty for nil)") }, singleLine = true)
	Toggle("org-log-state-notes-insert-after-drawers", afterDrawers, onAfterDrawers)
}

@Composable
private fun EmacsBehaviorSection(
	refileFirst: Boolean,
	onRefileFirst: (Boolean) -> Unit,
	enforceTodo: Boolean,
	onEnforceTodo: (Boolean) -> Unit,
	enforceBoxes: Boolean,
	onEnforceBoxes: (Boolean) -> Unit,
) {
	Toggle("org-reverse-note-order (refile goes first)", refileFirst, onRefileFirst)
	Toggle("org-enforce-todo-dependencies", enforceTodo, onEnforceTodo)
	Toggle("org-enforce-todo-checkbox-dependencies", enforceBoxes, onEnforceBoxes)
}

@Composable
private fun EmacsPrioritiesSection(
	highest: String,
	onHighest: (String) -> Unit,
	lowest: String,
	onLowest: (String) -> Unit,
	default: String,
	onDefault: (String) -> Unit,
	warningDays: String,
	onWarningDays: (String) -> Unit,
) {
	Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
		OutlinedTextField(highest, onHighest, Modifier.weight(1f), label = { Text("Highest") }, singleLine = true)
		OutlinedTextField(lowest, onLowest, Modifier.weight(1f), label = { Text("Lowest") }, singleLine = true)
		OutlinedTextField(default, onDefault, Modifier.weight(1f), label = { Text("Default") }, singleLine = true)
	}
	NumberField("org-deadline-warning-days", warningDays, onWarningDays)
}
