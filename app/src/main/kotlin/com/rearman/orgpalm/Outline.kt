package com.rearman.orgpalm

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rearman.orgpalm.org.Entry
import kotlinx.coroutines.flow.first

// One line of the tree: a file's name, a heading, or a heading's body.
private sealed class Line(val key: String) {
	class FileName(key: String, val fileKey: String, val item: Loaded, val isOpen: Boolean) : Line(key)
	class Heading(
		key: String,
		val fileKey: String,
		val headingKey: String,
		val displayTitle: String,
		val item: Loaded,
		val index: Int,
		val entry: Entry,
		val toggles: Boolean,
		val isOpen: Boolean,
	) : Line(key)
	class Body(key: String, val entry: Entry, val trimmedBody: String) : Line(key)
}

// The outline browser (PLAN.md phase 7): each file, & its headings as a collapsible tree. A file opens
// to its top-level headings, as Org's overview shows them, & each heading opens to its body, when
// [bodies] is set, & its children, one level a time: a close closes all below it. A tap on a file's
// name calls [onFile] (the top level of the file, for the picker), & on a heading [onHeading]; the
// expand/collapse icon buttons open & close. [reveal] opens the tree to its heading, & that heading
// itself, & centers it. The open marks & the line at the center outlive a rotation.
@Composable
fun OutlineTree(
	loaded: List<Loaded>,
	modifier: Modifier,
	onFile: ((Loaded) -> Unit)?,
	bodies: Boolean = false,
	reveal: Place? = null,
	onHeading: (Loaded, Entry) -> Unit,
) {
	// Open files & headings, keyed by document URI string & by URI string + heading line index.
	val open = rememberSaveable(saver = OpenSaver) { mutableStateMapOf<String, Boolean>().apply { reveal?.let { putAll(pathTo(it)) } } }
	val lines by remember(loaded, bodies) {
		derivedStateOf {
			val out = ArrayList<Line>()
			for (item in loaded) {
				val fileKey = item.uri.toString()
				val fileOpen = open[fileKey] == true
				out += Line.FileName("f:$fileKey", fileKey, item, fileOpen)
				if (!fileOpen) continue
				val entries = item.file.entries
				// Show an entry when every ancestor is open: track the level below which entries hide.
				var hideBelow = Int.MAX_VALUE
				entries.forEachIndexed { i, e ->
					if (e.level > hideBelow) return@forEachIndexed
					hideBelow = Int.MAX_VALUE
					val headingKey = "$fileKey#${e.anchor.lineIndex}"
					val hasChildren = i + 1 < entries.size && entries[i + 1].level > e.level
					val hasBody = bodies && e.body.isNotBlank()
					val headingOpen = open[headingKey] == true
					if (hasChildren && !headingOpen) hideBelow = e.level
					val displayTitle = if (e.state != null) "${e.state} ${e.title}" else e.title
					out += Line.Heading("h:$headingKey", fileKey, headingKey, displayTitle, item, i, e, hasChildren || hasBody, headingOpen)
					if (hasBody && headingOpen) out += Line.Body("b:$headingKey", e, e.body.trimEnd())
				}
			}
			out
		}
	}
	val revealKey = reveal?.heading?.let { "h:${reveal.uri}#${it.anchor.lineIndex}" }
	val state = rememberCenteredListState(revealKey?.let { k -> lines.indexOfFirst { it.key == k } }?.takeIf { it >= 0 })
	LaunchedEffect(reveal, loaded) {
		if (reveal == null) return@LaunchedEffect
		open.putAll(pathTo(reveal))
		val key = revealKey ?: return@LaunchedEffect
		val idx = snapshotFlow { lines.indexOfFirst { it.key == key } }.first { it >= 0 }
		state.scrollToItem(idx)
	}
	LazyColumn(
		modifier = modifier,
		state = state,
		contentPadding = if (bodies) PaddingValues(bottom = 88.dp) else PaddingValues(0.dp),
	) {
		items(lines, key = { it.key }, contentType = { it::class }) { line ->
			when (line) {
				is Line.FileName -> Row(
					Modifier.fillMaxWidth().heightIn(min = 48.dp).animateItem(),
					verticalAlignment = Alignment.CenterVertically,
				) {
					val fileKey = line.fileKey
					ExpandToggle(line.isOpen) { if (line.isOpen) closeFile(open, fileKey) else open[fileKey] = true }
					Text(
						line.item.file.path,
						Modifier
							.weight(1f)
							.heightIn(min = 48.dp)
							.let { m ->
								onFile?.let { f -> m.clickable(onClickLabel = "Pick file") { f(line.item) } }
									?: m.clickable(onClickLabel = if (line.isOpen) "Collapse file" else "Expand file") {
										if (line.isOpen) closeFile(open, fileKey) else open[fileKey] = true
									}
							}
							.padding(horizontal = 8.dp, vertical = 12.dp),
						style = MaterialTheme.typography.titleSmall,
					)
				}
				is Line.Heading -> Row(
					Modifier
						.fillMaxWidth()
						.heightIn(min = 48.dp)
						.padding(start = (16 * minOf(line.entry.level, 6)).dp)
						.animateItem(),
					verticalAlignment = Alignment.CenterVertically,
				) {
					if (line.toggles) {
						ExpandToggle(line.isOpen) {
							if (line.isOpen) closeHeading(open, line.fileKey, line.item.file.entries, line.index) else open[line.headingKey] = true
						}
					} else {
						Spacer(Modifier.width(48.dp))
					}
					Text(
						line.displayTitle,
						Modifier
							.weight(1f)
							.heightIn(min = 48.dp)
							.clickable(onClickLabel = "Open heading") { onHeading(line.item, line.entry) }
							.padding(horizontal = 8.dp, vertical = 12.dp),
						style = MaterialTheme.typography.bodyMedium,
						fontWeight = if (line.entry.level == 1) FontWeight.Medium else FontWeight.Normal,
					)
				}
				is Line.Body -> Text(
					line.trimmedBody,
					Modifier
						.fillMaxWidth()
						.padding(start = (16 * minOf(line.entry.level, 6) + 56).dp, end = 12.dp, bottom = 8.dp)
						.animateItem(),
					style = MaterialTheme.typography.bodySmall,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
			}
		}
	}
}

// The open marks, saved as the list of the open keys.
private val OpenSaver = listSaver<SnapshotStateMap<String, Boolean>, String>(
	save = { m -> m.filterValues { it }.keys.toList() },
	restore = { keys -> mutableStateMapOf<String, Boolean>().apply { keys.forEach { put(it, true) } } },
)

// Closes a file & every heading in it.
private fun closeFile(open: SnapshotStateMap<String, Boolean>, fileKey: String) {
	open.keys.filter { it == fileKey || it.startsWith("$fileKey#") }.forEach { open.remove(it) }
}

// Closes the heading at [index] of [entries] & every heading below it.
private fun closeHeading(open: SnapshotStateMap<String, Boolean>, fileKey: String, entries: List<Entry>, index: Int) {
	val level = entries[index].level
	var j = index
	do {
		open.remove("$fileKey#${entries[j].anchor.lineIndex}")
		j++
	} while (j < entries.size && entries[j].level > level)
}

// The open marks that show [place]'s heading opened: its file, each ancestor, & the heading itself.
private fun pathTo(place: Place): Map<String, Boolean> {
	val fileKey = place.uri.toString()
	val heading = place.heading ?: return mapOf(fileKey to true)
	val entries = place.file.entries
	val at = entries.indexOfFirst { it.anchor.lineIndex == heading.anchor.lineIndex }
	val marks = mutableMapOf(fileKey to true, "$fileKey#${heading.anchor.lineIndex}" to true)
	var level = heading.level
	for (j in at - 1 downTo 0) {
		if (entries[j].level < level) {
			level = entries[j].level
			marks["$fileKey#${entries[j].anchor.lineIndex}"] = true
		}
	}
	return marks
}

@Composable
private fun ExpandToggle(isOpen: Boolean, onClick: () -> Unit) {
	IconButton(onClick = onClick) {
		Icon(
			painterResource(if (isOpen) R.drawable.ic_expand_more else R.drawable.ic_chevron_right),
			contentDescription = if (isOpen) "Collapse" else "Expand",
		)
	}
}
