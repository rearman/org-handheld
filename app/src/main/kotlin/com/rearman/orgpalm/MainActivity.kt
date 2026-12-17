package com.rearman.orgpalm

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rearman.orgpalm.org.OrgFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.IdentityHashMap

class MainActivity : ComponentActivity() {
	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		if (savedInstanceState == null) handleWidgetIntent(intent)
		enableEdgeToEdge()
		setContent { OrgPalmTheme { App() } }
	}

	override fun onNewIntent(intent: Intent) {
		super.onNewIntent(intent)
		setIntent(intent)
		handleWidgetIntent(intent)
	}

	private fun handleWidgetIntent(intent: Intent?) {
		WidgetActions.parse(intent)?.let { action ->
			ViewModelProvider(this)[AppModel::class.java].requestAction(action)
		}
	}
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OrgPalmTheme(model: AppModel = viewModel(), content: @Composable () -> Unit) {
	// Until the store is read, the theme is the phone's, so a picked one can show a frame late.
	val theme by model.theme.collectAsStateWithLifecycle()
	val dark = when (theme) {
		Theme.SYSTEM -> isSystemInDarkTheme()
		Theme.LIGHT -> false
		Theme.DARK -> true
	}
	val context = LocalContext.current
	val activity = context as? ComponentActivity
	DisposableEffect(activity, dark) {
		activity?.enableEdgeToEdge(
			statusBarStyle = if (dark) {
				SystemBarStyle.dark(AndroidColor.TRANSPARENT)
			} else {
				SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
			},
			navigationBarStyle = if (dark) {
				SystemBarStyle.dark(AndroidColor.TRANSPARENT)
			} else {
				SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
			},
		)
		onDispose {}
	}
	val colors = remember(dark, context) {
		when {
			Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
			dark -> darkColorScheme()
			else -> lightColorScheme()
		}
	}
	MaterialExpressiveTheme(
		colorScheme = colors,
		motionScheme = MotionScheme.expressive(),
		content = content,
	)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun App(model: AppModel = viewModel()) {
	val foldersState by model.folders.collectAsStateWithLifecycle()
	val loaded by model.loaded.collectAsStateWithLifecycle()
	val files = remember(loaded) { loaded.map { it.file } }
	val error by model.error.collectAsStateWithLifecycle()
	val filtersState by model.filters.collectAsStateWithLifecycle()
	val filters = filtersState ?: Filters.STARTING
	val today by model.today.collectAsStateWithLifecycle()
	val sheetDraft by model.sheetDraft.collectAsStateWithLifecycle()
	val walked by model.walked.collectAsStateWithLifecycle()
	val pendingAction by model.pendingAction.collectAsStateWithLifecycle()

	var route by rememberSaveable(stateSaver = RouteSaver) { mutableStateOf<Route>(Route.Timeline(Level.DAY)) }
	val backStack = rememberSaveable(saver = BackStackSaver) { mutableStateListOf<Route>() }
	var focus by rememberSaveable { mutableStateOf(LocalDate.now()) }
	var reveal by remember { mutableStateOf<Place?>(null) }

	val snackbarHostState = remember { SnackbarHostState() }
	val scope = rememberCoroutineScope()
	val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

	fun navigate(to: Route) {
		if (to != route) {
			backStack.add(route)
			route = to
		}
	}

	fun popBack() {
		if (backStack.isNotEmpty()) {
			route = backStack.removeAt(backStack.lastIndex)
			reveal = null
		}
	}

	BackHandler(enabled = backStack.isNotEmpty()) { popBack() }
	val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { model.addFolder(it) } }

	// Alarms post through a notification, which API 33 & up asks the user to allow.
	val context = LocalContext.current
	val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
	LaunchedEffect(Unit) {
		val asks = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
		if (asks && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
			notify.launch(Manifest.permission.POST_NOTIFICATIONS)
		}
	}

	// On start & on each return to the front.
	LifecycleEventEffect(Lifecycle.Event.ON_START) { model.walk() }

	// Consume widget deep-link actions once folders (and files, for capture/entry) are loaded.
	LaunchedEffect(pendingAction, foldersState, walked) {
		val action = pendingAction ?: return@LaunchedEffect
		val currentFolders = foldersState ?: return@LaunchedEffect
		if (currentFolders.isEmpty()) {
			model.clearAction()
			return@LaunchedEffect
		}
		when (action) {
			is AppAction.OpenTimeline -> {
				focus = action.date
				route = Route.Timeline(action.level)
				reveal = null
				model.closeSheet()
				model.clearAction()
			}
			AppAction.Capture -> {
				if (!walked) return@LaunchedEffect
				model.openCapture()
				model.clearAction()
			}
			is AppAction.OpenEntry -> {
				focus = action.date
				route = Route.Timeline(action.level)
				reveal = null
				if (!walked) return@LaunchedEffect
				val item = model.loaded.value.firstOrNull { it.uri.toString() == action.uri }
				val entry = item?.file?.entries?.firstOrNull {
					it.anchor.lineIndex == action.lineIndex && it.anchor.headingLine == action.headingLine
				} ?: item?.file?.entries?.firstOrNull { it.anchor.headingLine == action.headingLine }
				if (item != null && entry != null) {
					model.openEdit(Place(item.uri, item.file, entry))
				}
				model.clearAction()
			}
		}
	}

	val folders = foldersState
	if (folders == null) {
		// Wait for DataStore to emit folders so SettingsScreen doesn't flash on cold start.
		Scaffold { innerPadding ->
			Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
				CircularProgressIndicator()
			}
		}
		return
	}

	// If the currently open saved filter was deleted, fall back cleanly to the timeline.
	val activeSaved = (route as? Route.Filter)?.let { r ->
		val pool = if (r.builtIn) Filters.BUILT_IN else filters
		pool.firstOrNull { it.name == r.name }
	}
	val effectiveRoute = if (route is Route.Filter && activeSaved == null) Route.Timeline(Level.DAY) else route
	val forcedSettings = folders.isEmpty()
	val settingsShown = forcedSettings || effectiveRoute == Route.Settings
	val shownRoute = if (settingsShown) Route.Settings else effectiveRoute
	val showBackIcon = !forcedSettings && backStack.isNotEmpty() && shownRoute !is Route.Timeline

	Scaffold(
		modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
		snackbarHost = { SnackbarHost(snackbarHostState) },
		topBar = {
			TopAppBar(
				scrollBehavior = scrollBehavior,
				navigationIcon = {
					if (showBackIcon) {
						IconButton(onClick = { popBack() }) {
							Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
						}
					}
				},
				// The date bar sits in the title's place on the timeline, to leave the body more room.
				title = {
					when (shownRoute) {
						Route.Settings -> Text("Settings")
						is Route.Timeline -> DateBar(shownRoute.level, focus, today) { focus = it }
						Route.Outline -> Text("Outline")
						Route.EditFilters -> Text("Edit filters")
						is Route.Filter -> Text(shownRoute.name)
					}
				},
				actions = {
					if (!settingsShown) {
						ViewsMenu(effectiveRoute, filters) { picked ->
							reveal = null
							navigate(picked)
						}
						if (!forcedSettings) {
							IconButton(onClick = { navigate(Route.Settings) }) {
								Icon(painterResource(R.drawable.ic_settings), contentDescription = "Settings")
							}
						}
					}
				},
			)
		},
		floatingActionButton = {
			if (!settingsShown && shownRoute != Route.EditFilters) {
				FloatingActionButton(onClick = { model.openCapture() }) {
					Icon(painterResource(R.drawable.ic_add), contentDescription = "New entry")
				}
			}
		},
	) { padding ->
		Column(Modifier.padding(padding).fillMaxSize()) {
			error?.let {
				Surface(
					color = MaterialTheme.colorScheme.errorContainer,
					contentColor = MaterialTheme.colorScheme.onErrorContainer,
					shape = MaterialTheme.shapes.small,
					modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
				) {
					Text(it, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
				}
			}
			val uriByFile = remember(loaded) {
				IdentityHashMap<OrgFile, Uri>(loaded.size).apply {
					for (item in loaded) put(item.file, item.uri)
				}
			}
			val placeOf = remember(uriByFile) {
				{ row: AgendaRow -> uriByFile[row.file]?.let { Place(it, row.file, row.entry) } }
			}
			val open: (AgendaRow) -> Unit = { row -> placeOf(row)?.let { model.openEdit(it) } }
			val show: (AgendaRow) -> Unit = { row ->
				placeOf(row)?.let {
					reveal = it
					navigate(Route.Outline)
				}
			}
			AnimatedContent(
				targetState = shownRoute,
				transitionSpec = { fadeIn() togetherWith fadeOut() },
				contentKey = { r ->
					when (r) {
						is Route.Timeline -> "timeline"
						Route.Outline -> "outline"
						is Route.Filter -> "filter:${r.builtIn}:${r.name}"
						Route.EditFilters -> "editFilters"
						Route.Settings -> "settings"
					}
				},
				label = "route",
				modifier = Modifier.weight(1f).fillMaxWidth(),
			) { targetRoute ->
				when (targetRoute) {
					Route.Settings -> SettingsScreen(
						model = model,
						folders = folders,
						onAddFolder = { pick.launch(null) },
						onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
					)
					Route.EditFilters -> FilterEditor(model) {
						if (backStack.isNotEmpty()) popBack() else route = Route.Timeline(Level.DAY)
					}
					Route.Outline -> OutlineTree(loaded, Modifier.fillMaxSize(), null, bodies = true, reveal = reveal) { item, e ->
						model.openEdit(Place(item.uri, item.file, e))
					}
					is Route.Filter -> activeSaved?.let { saved ->
						key(saved.name) { FilterView(files, saved, today, open, show) }
					}
					is Route.Timeline -> Timeline(files, targetRoute.level, { navigate(Route.Timeline(it)) }, focus, { focus = it }, today, open, show)
				}
			}
		}
	}

	sheetDraft?.let { EntrySheet(model, it) { model.closeSheet() } }
}

private val TIME = DateTimeFormatter.ofPattern("HH:mm")
private val ListFabPadding = PaddingValues(bottom = 88.dp)

@Composable
private fun Header(text: String) {
	Column {
		HorizontalDivider()
		Text(
			text,
			Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
			style = MaterialTheme.typography.titleSmall,
			color = MaterialTheme.colorScheme.primary,
		)
	}
}

@Composable
private fun SemanticBadge(text: String, containerColor: Color, contentColor: Color) {
	Surface(
		color = containerColor,
		contentColor = contentColor,
		shape = MaterialTheme.shapes.extraSmall,
	) {
		Text(
			text,
			Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
			style = MaterialTheme.typography.labelSmall,
			fontWeight = FontWeight.SemiBold,
		)
	}
}

// Time, leaders, state, priority, title, tags (own, then inherited), & category. A tap opens the sheet,
// & a long press shows the entry in the outline. Each row sits in a surface of the colors of the Day &
// Week grids: a timed row's, else an untimed row's.
@Composable
fun AgendaLine(row: AgendaRow, onOpen: (AgendaRow) -> Unit, onShow: (AgendaRow) -> Unit) {
	val e = row.entry
	val colors = MaterialTheme.colorScheme
	val fill = if (row.time != null) colors.primaryContainer else colors.secondaryContainer
	val ink = if (row.time != null) colors.onPrimaryContainer else colors.onSecondaryContainer
	val timeText = remember(row.time) { row.time?.let { TIME.format(it) } }
	val tagsText = remember(e.tags) { if (e.tags.isNotEmpty()) e.tags.joinToString(":", ":", ":") else null }
	val inheritedText = remember(e.inheritedTags) { if (e.inheritedTags.isNotEmpty()) e.inheritedTags.joinToString(":", ":", ":") else null }
	Surface(
		color = fill,
		contentColor = ink,
		shape = MaterialTheme.shapes.small,
		modifier = Modifier
			.fillMaxWidth()
			.padding(horizontal = 12.dp, vertical = 4.dp),
	) {
		Column(
			Modifier
				.fillMaxWidth()
				.heightIn(min = 48.dp)
				.combinedClickable(
					onClickLabel = "Edit entry",
					onLongClickLabel = "Show in outline",
					onLongClick = { onShow(row) },
				) { onOpen(row) }
				.padding(horizontal = 12.dp, vertical = 8.dp),
			verticalArrangement = Arrangement.spacedBy(4.dp),
		) {
			Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
				timeText?.let { Text(it, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium) }
				for (leader in row.leaders) {
					Text(leader, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
				}
				e.state?.let {
					SemanticBadge(
						text = it,
						containerColor = if (e.done) colors.tertiaryContainer else colors.errorContainer,
						contentColor = if (e.done) colors.onTertiaryContainer else colors.onErrorContainer,
					)
				}
				e.priority?.let {
					SemanticBadge(
						text = "[#$it]",
						containerColor = colors.surfaceContainerHighest,
						contentColor = colors.onSurface,
					)
				}
				Text(row.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
			}
			Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
				Text(e.category, style = MaterialTheme.typography.labelMedium)
				tagsText?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
				inheritedText?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
			}
		}
	}
}

// A saved filter's blocks, each under its header; a byTag block heads each tag's rows w/ the tag.
@Composable
fun FilterView(files: List<OrgFile>, filter: SavedFilter, today: LocalDate, onOpen: (AgendaRow) -> Unit, onShow: (AgendaRow) -> Unit) {
	val flat by produceState(initialValue = emptyList<FilterItem>(), files, filter, today) {
		value = withContext(Dispatchers.Default) {
			val blocks = filter.blocks.map { Filters.rows(it, files, today) }
			val out = ArrayList<FilterItem>()
			val seen = HashMap<String, Int>()
			blocks.forEachIndexed { i, b ->
				out += FilterItem.BlockHeader("block:$i", b.block.header)
				seen.clear()
				var last: String? = null
				b.rows.forEachIndexed { n, (group, row) ->
					if (b.block.byTag && (n == 0 || group != last)) {
						val gBase = "block:$i:group:${group ?: ""}"
						val gCount = seen[gBase] ?: 0
						seen[gBase] = gCount + 1
						val gKey = if (gCount == 0) gBase else "$gBase:$gCount"
						out += FilterItem.GroupHeader(gKey, group ?: "(no tag)")
					}
					last = group
					val rBase = "block:$i:row:${System.identityHashCode(row.file)}:${row.entry.anchor.lineIndex}"
					val rCount = seen[rBase] ?: 0
					seen[rBase] = rCount + 1
					val rKey = if (rCount == 0) rBase else "$rBase:$rCount"
					out += FilterItem.RowItem(rKey, row)
				}
			}
			out
		}
	}
	LazyColumn(Modifier.fillMaxSize(), rememberCenteredListState(), contentPadding = ListFabPadding) {
		items(flat, key = { it.key }, contentType = { it::class }) { item ->
			when (item) {
				is FilterItem.BlockHeader -> Header(item.text)
				is FilterItem.GroupHeader -> Text(
					item.label,
					Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp).semantics { heading() },
					style = MaterialTheme.typography.labelLarge,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
				is FilterItem.RowItem -> AgendaLine(item.row, onOpen, onShow)
			}
		}
	}
}

private sealed class FilterItem(val key: String) {
	class BlockHeader(key: String, val text: String) : FilterItem(key)
	class GroupHeader(key: String, val label: String) : FilterItem(key)
	class RowItem(key: String, val row: AgendaRow) : FilterItem(key)
}

private sealed interface Route {
	data class Timeline(val level: Level) : Route
	data object Outline : Route
	data class Filter(val name: String, val builtIn: Boolean) : Route
	data object EditFilters : Route
	data object Settings : Route
}

private fun encodeRoute(r: Route): String = when (r) {
	is Route.Timeline -> "T:${r.level.name}"
	Route.Outline -> "O"
	is Route.Filter -> (if (r.builtIn) "B:" else "F:") + r.name
	Route.EditFilters -> "E"
	Route.Settings -> "S"
}

private fun decodeRoute(s: String): Route = when {
	s.startsWith("T:") -> Route.Timeline(runCatching { Level.valueOf(s.removePrefix("T:")) }.getOrDefault(Level.DAY))
	s == "O" -> Route.Outline
	s.startsWith("B:") -> Route.Filter(s.removePrefix("B:"), builtIn = true)
	s.startsWith("F:") -> Route.Filter(s.removePrefix("F:"), builtIn = false)
	s == "E" -> Route.EditFilters
	s == "S" -> Route.Settings
	else -> Route.Timeline(Level.DAY)
}

private val RouteSaver = Saver<Route, String>(
	save = { encodeRoute(it) },
	restore = { decodeRoute(it) },
)

private val BackStackSaver = listSaver<SnapshotStateList<Route>, String>(
	save = { it.map(::encodeRoute) },
	restore = { it.map(::decodeRoute).toMutableStateList() },
)

// The views menu: the timeline, the outline browser, a saved or built-in filter, or the filter editor.
@Composable
private fun ViewsMenu(current: Route, filters: List<SavedFilter>, onPick: (Route) -> Unit) {
	var open by remember { mutableStateOf(false) }
	val label = when (current) {
		is Route.Timeline -> "Timeline"
		Route.Outline -> "Outline"
		is Route.Filter -> current.name
		Route.EditFilters -> "Edit filters"
		Route.Settings -> "Settings"
	}
	Box {
		TextButton(onClick = { open = true }) {
			Text(label)
			Spacer(Modifier.width(2.dp))
			Icon(painterResource(R.drawable.ic_expand_more), contentDescription = null, modifier = Modifier.size(18.dp))
		}
		DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
			DropdownMenuItem(text = { Text("Timeline") }, onClick = { onPick(Route.Timeline(Level.DAY)); open = false })
			DropdownMenuItem(text = { Text("Outline") }, onClick = { onPick(Route.Outline); open = false })
			HorizontalDivider()
			for (f in Filters.BUILT_IN) {
				DropdownMenuItem(text = { Text(f.name) }, onClick = { onPick(Route.Filter(f.name, builtIn = true)); open = false })
			}
			for (f in filters) {
				DropdownMenuItem(text = { Text(f.name) }, onClick = { onPick(Route.Filter(f.name, builtIn = false)); open = false })
			}
			HorizontalDivider()
			DropdownMenuItem(text = { Text("Edit filters") }, onClick = { onPick(Route.EditFilters); open = false })
		}
	}
}
