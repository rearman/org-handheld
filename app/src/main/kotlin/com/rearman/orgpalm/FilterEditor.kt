package com.rearman.orgpalm

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.json.JSONArray
import org.json.JSONObject

// A block as the editor holds it: each set as the text typed, words split on save.
private data class BlockDraft(
	val header: String = "",
	val span: String = "",
	val states: String = "",
	val tags: String = "",
	val categories: String = "",
	val stuck: Boolean = false,
	val byTag: Boolean = false,
) {
	fun block(): Block = Block(
		header = header.trim(),
		span = span.trim().toLongOrNull()?.coerceAtLeast(0) ?: 0,
		states = words(states),
		tags = words(tags),
		categories = words(categories),
		stuck = stuck,
		byTag = byTag,
	)

	companion object {
		fun of(b: Block) = BlockDraft(
			b.header,
			if (b.span > 0) b.span.toString() else "",
			b.states.joinToString(" "),
			b.tags.joinToString(" "),
			b.categories.joinToString(" "),
			b.stuck,
			b.byTag,
		)

		private fun words(text: String): Set<String> = text.split(' ', '\t', ',').filter { it.isNotEmpty() }.toSet()
	}
}

private data class FilterDraft(val name: String, val blocks: List<BlockDraft>)

private val FilterDraftsSaver = Saver<SnapshotStateList<FilterDraft>, String>(
	save = { list ->
		JSONArray().apply {
			for (f in list) {
				put(
					JSONObject().apply {
						put("name", f.name)
						put(
							"blocks",
							JSONArray().apply {
								for (b in f.blocks) {
									put(
										JSONObject().apply {
											put("header", b.header)
											put("span", b.span)
											put("states", b.states)
											put("tags", b.tags)
											put("categories", b.categories)
											put("stuck", b.stuck)
											put("byTag", b.byTag)
										},
									)
								}
							},
						)
					},
				)
			}
		}.toString()
	},
	restore = { raw ->
		val out = mutableStateListOf<FilterDraft>()
		val arr = JSONArray(raw)
		for (i in 0 until arr.length()) {
			val fo = arr.getJSONObject(i)
			val ba = fo.getJSONArray("blocks")
			val blocks = ArrayList<BlockDraft>(ba.length())
			for (j in 0 until ba.length()) {
				val bo = ba.getJSONObject(j)
				blocks.add(
					BlockDraft(
						header = bo.optString("header"),
						span = bo.optString("span"),
						states = bo.optString("states"),
						tags = bo.optString("tags"),
						categories = bo.optString("categories"),
						stuck = bo.optBoolean("stuck"),
						byTag = bo.optBoolean("byTag"),
					),
				)
			}
			out.add(FilterDraft(fo.optString("name"), blocks))
		}
		out
	},
)

// The editor of the saved filters, in two pages. The first lists the filters by name; a tap on one
// opens the second, which holds that filter's name & its blocks, each in a card of its own, w/
// blocks added & removed & the filter deleted. Back (the button or the gesture) returns to the list.
// A block w/ a span shows that many days of the agenda from today; else it lists the entries that
// match its states, tags, & categories (words apart), or the stuck projects, sorted by tag w/ "By
// tag". Save on the list stores them all; a filter w/o a name is dropped.
@Composable
fun FilterEditor(model: AppModel, onDone: () -> Unit) {
	val storedFilters by model.filters.collectAsStateWithLifecycle()
	val initial = storedFilters ?: return
	val drafts = rememberSaveable(initial, saver = FilterDraftsSaver) {
		mutableStateListOf<FilterDraft>().apply {
			addAll(initial.map { f -> FilterDraft(f.name, f.blocks.map { BlockDraft.of(it) }) })
		}
	}
	var opened by rememberSaveable { mutableStateOf<Int?>(null) }
	var error by remember { mutableStateOf<String?>(null) }
	val fi = opened?.takeIf { it in drafts.indices }
	if (fi != null) {
		BackHandler { opened = null }
	}
	AnimatedContent(
		targetState = fi,
		transitionSpec = { fadeIn() togetherWith fadeOut() },
		label = "filterEditor",
	) { targetFi ->
		if (targetFi == null || targetFi !in drafts.indices) {
			val builtInNames = remember { Filters.BUILT_IN.map { it.name }.toSet() }
			FilterList(
				drafts,
				error = error,
				onOpen = { error = null; opened = it },
				onAdd = { error = null; drafts.add(FilterDraft("", listOf(BlockDraft()))); opened = drafts.lastIndex },
				onSave = {
					val trimmed = drafts.map { it.copy(name = it.name.trim()) }
					val blank = trimmed.any { it.name.isEmpty() }
					val clash = trimmed.firstOrNull { it.name in builtInNames }?.name
					val duplicate = run {
						val seen = HashSet<String>(trimmed.size)
						trimmed.firstOrNull { !seen.add(it.name) }?.name
					}
					when {
						blank -> error = "Every filter needs a name (or delete the unnamed filter)."
						clash != null -> error = "\"$clash\" is a built-in filter name; pick another."
						duplicate != null -> error = "Duplicate filter name \"$duplicate\"; pick unique names."
						else -> {
							model.saveFilters(trimmed.map { d -> SavedFilter(d.name, d.blocks.map { it.block() }) })
							onDone()
						}
					}
				},
				onCancel = onDone,
			)
		} else {
			FilterPage(
				drafts[targetFi],
				{ drafts[targetFi] = it },
				onBack = { opened = null },
				onDelete = { drafts.removeAt(targetFi); opened = null },
			)
		}
	}
}

// The filters by name, each w/ the headers of its blocks beneath.
@Composable
private fun FilterList(drafts: List<FilterDraft>, error: String?, onOpen: (Int) -> Unit, onAdd: () -> Unit, onSave: () -> Unit, onCancel: () -> Unit) {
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
			Column {
				drafts.forEachIndexed { fi, f ->
					ListItem(
						headlineContent = { Text(f.name.ifBlank { "(no name)" }) },
						supportingContent = { Text(f.blocks.joinToString(", ") { it.header.ifBlank { "(no header)" } }) },
						modifier = Modifier.clickable(onClickLabel = "Edit filter") { onOpen(fi) },
					)
					HorizontalDivider()
				}
			}
			error?.let {
				Surface(
					color = MaterialTheme.colorScheme.errorContainer,
					contentColor = MaterialTheme.colorScheme.onErrorContainer,
					shape = MaterialTheme.shapes.small,
					modifier = Modifier.fillMaxWidth(),
				) {
					Text(it, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
				}
			}
			OutlinedButton(onClick = onAdd) { Text("Add filter") }
			Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
				Button(onClick = onSave) { Text("Save filters") }
				TextButton(onClick = onCancel) { Text("Cancel") }
			}
		}
	}
}

// One filter's options: its name, then each block in a card.
@Composable
private fun FilterPage(f: FilterDraft, onChange: (FilterDraft) -> Unit, onBack: () -> Unit, onDelete: () -> Unit) {
	val currentF by rememberUpdatedState(f)
	val currentOnChange by rememberUpdatedState(onChange)
	var confirmDelete by remember { mutableStateOf(false) }
	val updateBlock = remember {
		{ bi: Int, nb: BlockDraft ->
			val cur = currentF
			currentOnChange(cur.copy(blocks = cur.blocks.toMutableList().also { it[bi] = nb }))
		}
	}
	val removeBlock = remember {
		{ bi: Int ->
			val cur = currentF
			currentOnChange(cur.copy(blocks = cur.blocks.filterIndexed { i, _ -> i != bi }))
		}
	}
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
			Row(verticalAlignment = Alignment.CenterVertically) {
				TextButton(onClick = onBack) {
					Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = null, modifier = Modifier.size(18.dp))
					Spacer(Modifier.width(4.dp))
					Text("All filters")
				}
				Spacer(Modifier.weight(1f))
				TextButton(
					onClick = { confirmDelete = true },
					colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
				) { Text("Delete filter") }
			}
			OutlinedTextField(f.name, { onChange(f.copy(name = it)) }, Modifier.fillMaxWidth(), label = { Text("Filter name") }, singleLine = true)
			f.blocks.forEachIndexed { bi, b ->
				key(bi) {
					BlockCard(bi, b, updateBlock, removeBlock)
				}
			}
			OutlinedButton(onClick = { onChange(f.copy(blocks = f.blocks + BlockDraft())) }) { Text("Add block") }
		}
	}
	if (confirmDelete) {
		AlertDialog(
			onDismissRequest = { confirmDelete = false },
			title = { Text("Delete filter?") },
			text = { Text("Delete \"${f.name.ifBlank { "(no name)" }}\"?") },
			confirmButton = {
				TextButton(
					onClick = { confirmDelete = false; onDelete() },
					colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
				) { Text("Delete") }
			},
			dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
		)
	}
}

@Composable
private fun BlockCard(
	index: Int,
	block: BlockDraft,
	onUpdate: (Int, BlockDraft) -> Unit,
	onRemove: (Int) -> Unit,
) {
	OutlinedCard(Modifier.fillMaxWidth()) {
		Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				Text("Block ${index + 1}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
				TextButton(
					onClick = { onRemove(index) },
					colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
				) { Text("Remove") }
			}
			OutlinedTextField(block.header, { onUpdate(index, block.copy(header = it)) }, Modifier.fillMaxWidth(), label = { Text("Block header") }, singleLine = true)
			OutlinedTextField(
				block.span,
				{ onUpdate(index, block.copy(span = it)) },
				Modifier.fillMaxWidth(),
				label = { Text("Agenda days from today (empty for a list)") },
				singleLine = true,
				keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
			)
			OutlinedTextField(block.states, { onUpdate(index, block.copy(states = it)) }, Modifier.fillMaxWidth(), label = { Text("TODO states") }, singleLine = true)
			OutlinedTextField(block.tags, { onUpdate(index, block.copy(tags = it)) }, Modifier.fillMaxWidth(), label = { Text("Tags") }, singleLine = true)
			OutlinedTextField(block.categories, { onUpdate(index, block.copy(categories = it)) }, Modifier.fillMaxWidth(), label = { Text("Categories") }, singleLine = true)
			Row(
				Modifier
					.fillMaxWidth()
					.heightIn(min = 48.dp)
					.toggleable(value = block.stuck, role = Role.Switch, onValueChange = { onUpdate(index, block.copy(stuck = it)) }),
				verticalAlignment = Alignment.CenterVertically,
			) {
				Text("Stuck projects", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
				Switch(checked = block.stuck, onCheckedChange = null)
			}
			Row(
				Modifier
					.fillMaxWidth()
					.heightIn(min = 48.dp)
					.toggleable(value = block.byTag, role = Role.Switch, onValueChange = { onUpdate(index, block.copy(byTag = it)) }),
				verticalAlignment = Alignment.CenterVertically,
			) {
				Text("By tag", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
				Switch(checked = block.byTag, onCheckedChange = null)
			}
		}
	}
}
