package com.rearman.orgpalm

import com.rearman.orgpalm.org.OrgFile
import com.rearman.orgpalm.org.OrgSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class WalkTest {
	private val stamp = Stamp(10, 100)

	// A Termux home w/ a git checkout: a dot-file, a dot-folder, a file that is no org file, & a
	// subfolder that holds one more.
	private val tree = mapOf(
		"org" to listOf(
			Doc("org/inbox.org", "inbox.org", false, stamp),
			Doc("org/.#inbox.org", ".#inbox.org", false, stamp),
			Doc("org/notes.txt", "notes.txt", false, stamp),
			Doc("org/.git", ".git", true, stamp),
			Doc("org/work", "work", true, stamp),
			Doc("org/a.org", "a.org", false, stamp),
		),
		"org/.git" to listOf(Doc("org/.git/x.org", "x.org", false, stamp)),
		"org/work" to listOf(Doc("org/work/plant.org", "plant.org", false, stamp)),
	)

	private fun paths(recursive: Boolean) = Walk.orgFiles("org", recursive) { tree.getValue(it) }.map { it.path }

	@Test
	fun flatFolderReadsItsOwnOrgFilesAndSkipsDotFiles() {
		assertEquals(listOf("a.org", "inbox.org"), paths(recursive = false))
	}

	@Test
	fun recursiveFolderAddsSubfoldersAndSkipsDotFolders() {
		assertEquals(listOf("a.org", "inbox.org", "work/plant.org"), paths(recursive = true))
	}

	// A file is read again when its size or its time changed, kept when neither did, & dropped when gone.
	@Test
	fun cacheRereadsOnlyChangedFilesAndDropsGoneOnes() {
		val cache = FileCache<String>()
		val reads = ArrayList<String>()
		val read = { key: String, f: Found -> reads.add(key); OrgFile.parse(f.path, "* $key\n", OrgSettings.STARTING) }
		cache.refresh(
			mapOf(
				"a" to Found("a", "a.org", Stamp(10, 100)),
				"b" to Found("b", "b.org", Stamp(10, 100)),
				"c" to Found("c", "c.org", Stamp(10, 100)),
				"d" to Found("d", "d.org", Stamp(10, 100)),
			),
			read,
		)
		reads.clear()
		cache.refresh(
			mapOf(
				"a" to Found("a", "a.org", Stamp(10, 100)),
				"b" to Found("b", "b.org", Stamp(11, 100)),
				"c" to Found("c", "c.org", Stamp(10, 101)),
			),
			read,
		)
		assertEquals(listOf("b", "c"), reads)
		assertEquals(listOf("a.org", "b.org", "c.org"), cache.files.map { it.second.path })
	}

	@Test
	fun recursiveWalkStopsAtSymlinkCycles() {
		val cyclic = mapOf(
			"root" to listOf(Doc("sub", "sub", true, stamp), Doc("root/a.org", "a.org", false, stamp)),
			"sub" to listOf(Doc("root", "loop", true, stamp), Doc("sub/b.org", "b.org", false, stamp)),
		)
		val found = Walk.orgFiles("root", recursive = true) { cyclic.getValue(it) }.map { it.path }
		assertEquals(listOf("a.org", "sub/b.org"), found)
	}

	@Test
	fun cacheRereadsWhenStampMetadataIsUnknownOrPathChanges() {
		val cache = FileCache<String>()
		val reads = ArrayList<String>()
		val read = { key: String, f: Found -> reads.add(key); OrgFile.parse(f.path, "* $key\n", OrgSettings.STARTING) }
		cache.refresh(
			mapOf(
				"u" to Found("u", "u.org", Stamp(-1, -1)),
				"r" to Found("r", "old.org", Stamp(10, 100)),
			),
			read,
		)
		reads.clear()
		cache.refresh(
			mapOf(
				"u" to Found("u", "u.org", Stamp(-1, -1)),
				"r" to Found("r", "new.org", Stamp(10, 100)),
			),
			read,
		)
		assertEquals(listOf("u", "r"), reads)
	}

	@Test
	fun cachePutAndRemapPreserveOrderAndSettings() {
		val cache = FileCache<String>()
		val read = { key: String, f: Found -> OrgFile.parse(f.path, "* TODO $key\n", OrgSettings.STARTING) }
		cache.refresh(
			linkedMapOf(
				"a" to Found("a", "a.org", Stamp(10, 100)),
				"b" to Found("b", "b.org", Stamp(10, 100)),
			),
			read,
		)
		val updatedA = OrgFile.parse("a.org", "* DONE a\n", OrgSettings.STARTING)
		cache.put("a", "a.org", Stamp(12, 200), updatedA)
		assertEquals(listOf("a.org", "b.org"), cache.files.map { it.second.path })
		assertEquals("DONE", cache.files[0].second.entries.single().state)

		val altSettings = OrgSettings.STARTING.copy(deadlineWarningDays = 3)
		cache.remap { old -> OrgFile(old.path, old.document, altSettings).also { it.entries } }
		assertEquals(listOf(3, 3), cache.files.map { it.second.settings.deadlineWarningDays })
		// Stamps stayed intact so refresh with matching stamps does not re-read.
		assertEquals(
			emptyList<Pair<String, Found>>(),
			cache.stale(
				linkedMapOf(
					"a" to Found("a", "a.org", Stamp(12, 200)),
					"b" to Found("b", "b.org", Stamp(10, 100)),
				),
			),
		)
	}
}
