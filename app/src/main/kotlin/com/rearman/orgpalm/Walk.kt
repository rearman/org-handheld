package com.rearman.orgpalm

import com.rearman.orgpalm.org.OrgFile

// The size & last-modified time of a document, as its provider reports them; a change in either sends
// the file to be read again.
data class Stamp(val size: Long, val modified: Long)

// One child of a folder, as the document provider lists it.
data class Doc(val id: String, val name: String, val folder: Boolean, val stamp: Stamp)

// An org file that the walk found: its document id, its path below the picked folder, & its stamp.
data class Found(val id: String, val path: String, val stamp: Stamp)

// A picked folder: its tree URI & whether its subfolders are read too.
data class Folder(val uri: String, val recursive: Boolean)

object Walk {
	// Cap recursion depth to guard against symlink cycles or pathological trees in SAF providers.
	const val MAX_DEPTH = 64

	// The .org files under the folder [root]: its own, & w/ [recursive] those of its subfolders up to
	// [maxDepth]. A name that begins w/ a dot is skipped, file or folder, as org-agenda-file-regexp
	// skips a dot-file. [children] lists a folder by its document id. Visited folder IDs are tracked so
	// symlink cycles cannot cause a StackOverflowError. The files come sorted by path, as
	// directory-files sorts a folder of org-agenda-files.
	fun orgFiles(root: String, recursive: Boolean, maxDepth: Int = MAX_DEPTH, children: (String) -> List<Doc>): List<Found> {
		val out = ArrayList<Found>()
		val visited = HashSet<String>()
		fun visit(id: String, prefix: String, depth: Int) {
			if (depth > maxDepth || !visited.add(id)) return
			for (d in children(id)) {
				when {
					d.name.startsWith(".") -> {}
					d.folder -> if (recursive) visit(d.id, prefix + d.name + "/", depth + 1)
					d.name.endsWith(".org") -> out.add(Found(d.id, prefix + d.name, d.stamp))
				}
			}
		}
		visit(root, "", 0)
		out.sortBy { it.path }
		return out
	}
}

// The parsed files of the walk, one per document key (its URI), each w/ the stamp & path at which it was read.
class FileCache<K> {
	private class Held(val path: String, val stamp: Stamp, val file: OrgFile)

	@Volatile
	private var held: Map<K, Held> = emptyMap()

	// The files w/ their keys, in the order of the last refresh.
	val files: List<Pair<K, OrgFile>> get() = held.map { (key, h) -> key to h.file }

	// Updates [key] in place (preserving order when already cached) after an in-app write.
	fun put(key: K, path: String, stamp: Stamp, file: OrgFile) {
		val next = LinkedHashMap<K, Held>(held.size + 1)
		next.putAll(held)
		next[key] = Held(path, stamp, file)
		held = next
	}

	// Re-wraps every cached file in place (e.g. after settings change) without changing keys or stamps.
	fun remap(transform: (OrgFile) -> OrgFile) {
		val old = held
		if (old.isEmpty()) return
		val next = LinkedHashMap<K, Held>(old.size)
		for ((key, h) in old) next[key] = Held(h.path, h.stamp, transform(h.file))
		held = next
	}

	// Drops [key], so that the next refresh reads it again: after the app writes the file, whose size &
	// time may not change at the provider's resolution.
	fun forget(key: K) {
		held = held - key
	}

	// Drops every file, so that the next refresh reads all again: after a change of the settings.
	fun clear() {
		held = emptyMap()
	}

	// Returns the entries of [found] that must be read: new, path changed, size or time changed, or
	// unknown metadata (< 0).
	fun stale(found: Map<K, Found>): List<Pair<K, Found>> {
		val old = held
		val out = ArrayList<Pair<K, Found>>()
		for ((key, f) in found) {
			val had = old[key]
			val validStamp = f.stamp.size >= 0 && f.stamp.modified >= 0
			if (had == null || !validStamp || had.stamp != f.stamp || had.path != f.path) {
				out.add(key to f)
			}
		}
		return out
	}

	// Applies [parsed] updates onto [found], keeping unchanged cached entries, dropping gone ones, &
	// keeping prior cache when a stale key is absent from [parsed].
	fun apply(found: Map<K, Found>, parsed: Map<K, OrgFile>) {
		val old = held
		val next = LinkedHashMap<K, Held>(found.size)
		for ((key, f) in found) {
			val fresh = parsed[key]
			if (fresh != null) {
				next[key] = Held(f.path, f.stamp, fresh)
			} else {
				val had = old[key]
				if (had != null) next[key] = had
			}
		}
		held = next
	}

	// Brings the cache to [found]: reads a file that is new, whose path changed, whose size or time
	// changed, or whose provider reports unknown metadata (< 0). Keeps the rest as they are, drops
	// files no longer found, & skips files for which [read] returns null (keeping prior cache if any).
	fun refresh(found: Map<K, Found>, read: (K, Found) -> OrgFile?) {
		val parsed = HashMap<K, OrgFile>()
		for ((key, f) in stale(found)) {
			read(key, f)?.let { parsed[key] = it }
		}
		apply(found, parsed)
	}
}
