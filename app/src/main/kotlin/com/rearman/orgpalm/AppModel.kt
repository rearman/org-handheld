package com.rearman.orgpalm

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rearman.orgpalm.org.Anchor
import com.rearman.orgpalm.org.Edit
import com.rearman.orgpalm.org.Entry
import com.rearman.orgpalm.org.FieldChange
import com.rearman.orgpalm.org.OrgFile
import com.rearman.orgpalm.org.OrgSettings
import com.rearman.orgpalm.org.OrgWriter
import com.rearman.orgpalm.org.WriteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

// A parsed file & the document it came from.
data class Loaded(val uri: Uri, val file: OrgFile)

// The outcome of a save, as the sheet shows it (PLAN.md phase 4).
sealed interface Saved {
	data object Done : Saved

	// The heading changed or went since the read; the form keeps the edit.
	data object Conflict : Saved

	// A planning field was locked at the read.
	data object Locked : Saved

	data class Blocked(val reason: String) : Saved

	// A refile across files whose source changed after the copy went into the target.
	data object CopyLeft : Saved

	data class Failed(val message: String) : Saved
}

// The folders, the walk, the parsed files, & the saves behind every screen.
class AppModel(app: Application) : AndroidViewModel(app) {
	private val stores = Stores(app)
	private val storage = Storage(app.contentResolver, app.cacheDir)
	private val cache = FileCache<Uri>()

	// One walk or save at a time, so that a save never reads a file while a walk replaces it.
	private val busy = Mutex()

	// Null until DataStore emits its first value, so cold-start screens never flash or overwrite stored
	// values with defaults.
	val folders: StateFlow<List<Folder>?> = stores.folders.stateIn(viewModelScope, SharingStarted.Eagerly, null)
	val settings: StateFlow<OrgSettings?> = stores.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
	val captureTarget: StateFlow<CaptureTarget?> = stores.captureTarget.stateIn(viewModelScope, SharingStarted.Eagerly, null)
	val filters: StateFlow<List<SavedFilter>?> = stores.filters.stateIn(viewModelScope, SharingStarted.Eagerly, null)
	val theme: StateFlow<Theme> = stores.theme.stateIn(viewModelScope, SharingStarted.Eagerly, Theme.SYSTEM)

	private val todayFlow = MutableStateFlow(LocalDate.now())
	val today: StateFlow<LocalDate> = todayFlow

	private val loadedFlow = MutableStateFlow<List<Loaded>>(emptyList())
	val loaded: StateFlow<List<Loaded>> = loadedFlow

	private val walkedFlow = MutableStateFlow(false)
	val walked: StateFlow<Boolean> = walkedFlow

	// Pending deep-link action from a home-screen widget, consumed once folders & files are ready.
	private val pendingActionFlow = MutableStateFlow<AppAction?>(null)
	val pendingAction: StateFlow<AppAction?> = pendingActionFlow

	fun requestAction(action: AppAction) {
		pendingActionFlow.value = action
	}

	fun clearAction() {
		pendingActionFlow.value = null
	}

	// The message of the last walk that failed, e.g. on a folder whose permission was revoked.
	private val errorFlow = MutableStateFlow<String?>(null)
	val error: StateFlow<String?> = errorFlow

	// Active edit/capture sheet draft, held here so it survives device rotation.
	private val sheetDraftFlow = MutableStateFlow<SheetDraft?>(null)
	val sheetDraft: StateFlow<SheetDraft?> = sheetDraftFlow

	fun openEdit(place: Place) {
		sheetDraftFlow.value = SheetDraft(isCapture = false, subject = place, target = null)
	}

	fun openCapture() {
		sheetDraftFlow.value = SheetDraft(isCapture = true, subject = null, target = findTarget(this))
	}

	fun closeSheet() {
		sheetDraftFlow.value = null
	}

	// Conflated trigger so repeated walk() calls coalesce into at most one follow-up walk.
	private val walkTrigger = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

	init {
		viewModelScope.launch { stores.seed() }
		viewModelScope.launch(Dispatchers.IO) {
			walkTrigger.collect {
				busy.withLock { walkLocked() }
			}
		}
	}

	// Walks every folder & re-reads each file whose size or time changed, under the stored settings.
	fun walk() {
		todayFlow.value = LocalDate.now()
		walkTrigger.tryEmit(Unit)
	}

	private suspend fun walkLocked() {
		val errors = ArrayList<String>()
		try {
			val s = stores.settings.first()
			val found = LinkedHashMap<Uri, Found>()
			val seenDocKeys = HashSet<String>()
			for (folder in stores.folders.first()) {
				val files = try {
					storage.orgFiles(folder)
				} catch (e: CancellationException) {
					throw e
				} catch (e: Exception) {
					errors.add(e.message ?: e.toString())
					continue
				}
				val authority = Uri.parse(folder.uri).authority ?: ""
				for ((uri, f) in files) {
					val docKey = "$authority:${f.id}"
					if (seenDocKeys.add(docKey)) found[uri] = f
				}
			}
			val stale = cache.stale(found)
			if (stale.isNotEmpty()) {
				val sem = Semaphore(WALK_CONCURRENCY)
				val parsed = ConcurrentHashMap<Uri, OrgFile>(stale.size)
				val readErrors = Collections.synchronizedList(ArrayList<String>())
				coroutineScope {
					for ((uri, f) in stale) {
						launch(Dispatchers.IO) {
							sem.withPermit {
								try {
									val text = storage.read(uri)
									val file = withContext(Dispatchers.Default) {
										OrgFile.parse(f.path, text, s).also { it.entries }
									}
									parsed[uri] = file
								} catch (e: CancellationException) {
									throw e
								} catch (e: Exception) {
									readErrors.add("${f.path}: ${e.message ?: e}")
								}
							}
						}
					}
				}
				errors.addAll(readErrors)
				cache.apply(found, parsed)
			} else {
				cache.apply(found, emptyMap())
			}
			publishLoaded()
			walkedFlow.value = true
			errorFlow.value = errors.takeIf { it.isNotEmpty() }?.joinToString("\n")
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			walkedFlow.value = true
			errorFlow.value = e.message ?: e.toString()
		}
	}

	// Keeps read & write access to a picked folder across restarts, adds it flat, & walks.
	fun addFolder(uri: Uri) {
		viewModelScope.launch(Dispatchers.IO) {
			val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
			val taken = runCatching { getApplication<Application>().contentResolver.takePersistableUriPermission(uri, flags) }
			if (taken.isFailure) {
				errorFlow.value = taken.exceptionOrNull()?.message ?: "Could not persist folder permission."
				return@launch
			}
			busy.withLock {
				stores.addFolder(uri.toString())
				walkLocked()
			}
		}
	}

	// Drops a folder from the list & gives back its permission, & walks; its files stay on the phone.
	fun removeFolder(folder: Folder) {
		viewModelScope.launch(Dispatchers.IO) {
			busy.withLock {
				stores.removeFolder(folder.uri)
				release(folder.uri)
				walkLocked()
			}
		}
	}

	// Puts a newly picked folder in the place of [folder], w/ its subfolder switch, & walks.
	fun replaceFolder(folder: Folder, uri: Uri) {
		viewModelScope.launch(Dispatchers.IO) {
			val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
			val taken = runCatching { getApplication<Application>().contentResolver.takePersistableUriPermission(uri, flags) }
			if (taken.isFailure) {
				errorFlow.value = taken.exceptionOrNull()?.message ?: "Could not persist folder permission."
				return@launch
			}
			busy.withLock {
				stores.replaceFolder(folder.uri, uri.toString())
				if (uri.toString() != folder.uri) release(folder.uri)
				walkLocked()
			}
		}
	}

	private fun release(uri: String) {
		val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
		// A permission already gone, e.g. revoked by the user, leaves naught to release.
		runCatching { getApplication<Application>().contentResolver.releasePersistableUriPermission(Uri.parse(uri), flags) }
	}

	fun setRecursive(folder: Folder, recursive: Boolean) {
		viewModelScope.launch(Dispatchers.IO) {
			busy.withLock {
				stores.setRecursive(folder.uri, recursive)
				walkLocked()
			}
		}
	}

	// Stores the settings & capture target atomically; when OrgSettings changed, re-wraps cached
	// documents in memory instead of re-reading from SAF.
	fun saveSettings(settings: OrgSettings, target: CaptureTarget) {
		viewModelScope.launch(Dispatchers.IO) {
			busy.withLock {
				val prev = stores.settings.first()
				stores.saveSettings(settings, target)
				if (settings != prev) {
					withContext(Dispatchers.Default) {
						cache.remap { old -> OrgFile(old.path, old.document, settings).also { it.entries } }
					}
					publishLoaded()
				}
			}
		}
	}

	fun setTheme(theme: Theme) {
		viewModelScope.launch {
			stores.setTheme(theme)
			Widgets.refreshAllAsync(getApplication<Application>(), forceDisk = false)
		}
	}

	fun saveFilters(filters: List<SavedFilter>) {
		viewModelScope.launch { stores.saveFilters(filters) }
	}

	// The file as the last walk read it, by its document URI: a fresh copy after a save or a re-read.
	fun current(uri: Uri): OrgFile? = loaded.value.firstOrNull { it.uri == uri }?.file

	// Whether a change of [entry] to [keyword] logs a note (OrgWriter.asksNote).
	fun asksNote(file: OrgFile, entry: Entry, keyword: String?): Boolean {
		val h = file.document.headings.firstOrNull { it.start == entry.anchor.lineIndex } ?: return false
		val s = settings.value ?: OrgSettings.STARTING
		return OrgWriter({ LocalDateTime.now() }, s).asksNote(file, h, keyword)
	}

	// Reads the file fresh, applies [edit], writes the whole file at once (DESIGN.md section 4 rule 3),
	// & updates the cache in place so the UI reflects the write immediately without a full SAF walk.
	// Runs in viewModelScope so dismissing the sheet or rotating cannot cancel an in-flight write.
	suspend fun save(uri: Uri, edit: Edit): Saved = locked {
		val s = stores.settings.first()
		val path = current(uri)?.path ?: uri.lastPathSegment ?: ""
		val before = storage.read(uri)
		val result = OrgWriter({ LocalDateTime.now() }, s).apply(OrgFile.parse(path, before, s), edit)
		if (result is WriteResult.Written) {
			writeAndCache(uri, path, result.text, before, s)
			publishLoaded()
		}
		saved(result)
	}

	// A new entry w/ [changes] under [parent] of [uri], or at its top level for none.
	suspend fun capture(uri: Uri, parent: Anchor?, changes: List<FieldChange>): Saved = save(uri, Edit.Insert(parent, changes))

	// The subtree at [anchor] of [source] moved under [target] of [dest] (its top level for none):
	// one write within a file; across files the target first, then the source, so that a failure
	// leaves a copy & never loses the entry.
	suspend fun refile(source: Uri, anchor: Anchor, dest: Uri, target: Anchor?): Saved {
		if (dest == source) return save(source, Edit.Refile(anchor, target))
		return locked {
			val s = stores.settings.first()
			val w = OrgWriter({ LocalDateTime.now() }, s)
			val srcPath = current(source)?.path ?: source.lastPathSegment ?: ""
			val dstPath = current(dest)?.path ?: dest.lastPathSegment ?: ""
			val srcBefore = storage.read(source)
			val subtree = w.subtree(srcBefore, anchor) ?: return@locked Saved.Conflict
			val dstBefore = storage.read(dest)
			val into = w.refileIn(dstBefore, target, subtree)
			if (into !is WriteResult.Written) return@locked saved(into)
			writeAndCache(dest, dstPath, into.text, dstBefore, s)
			try {
				val srcFresh = storage.read(source)
				when (val out = w.refileOut(srcFresh, subtree)) {
					is WriteResult.Written -> {
						writeAndCache(source, srcPath, out.text, srcFresh, s)
						publishLoaded()
						Saved.Done
					}
					else -> {
						publishLoaded()
						Saved.CopyLeft
					}
				}
			} catch (e: CancellationException) {
				throw e
			} catch (_: Exception) {
				publishLoaded()
				Saved.CopyLeft
			}
		}
	}

	// Creates [name] in [folder] on the user's request, & walks.
	suspend fun createFile(folder: Folder, name: String): Saved = locked(walkOnDone = true) {
		storage.create(folder, name) ?: return@locked Saved.Failed("The folder refused a new file $name")
		Saved.Done
	}

	// Executes [body] inside viewModelScope, narrowing NonCancellable to the write & cache update
	// (not waiting on [busy]) so UI dismissal or rotation cannot abort an in-flight write.
	private suspend fun locked(walkOnDone: Boolean = false, body: suspend () -> Saved): Saved = viewModelScope.async(Dispatchers.IO) {
		busy.withLock {
			withContext(NonCancellable) {
				val out = try {
					body()
				} catch (e: CancellationException) {
					throw e
				} catch (e: Exception) {
					Saved.Failed(e.message ?: e.toString())
				}
				val needsWalk = when (out) {
					Saved.Done -> walkOnDone
					Saved.Locked, is Saved.Blocked -> false
					Saved.Conflict, Saved.CopyLeft, is Saved.Failed -> true
				}
				if (needsWalk) walkLocked()
				out
			}
		}
	}.await()

	private suspend fun writeAndCache(uri: Uri, path: String, text: String, backupText: String, settings: OrgSettings) {
		storage.write(uri, text, backupText)
		val stamp = storage.stamp(uri)
		val parsed = withContext(Dispatchers.Default) {
			OrgFile.parse(path, text, settings).also { it.entries }
		}
		cache.put(uri, path, stamp, parsed)
	}

	private fun publishLoaded() {
		val updated = cache.files.map { (uri, file) -> Loaded(uri, file) }
		loadedFlow.value = updated
		val app = getApplication<Application>()
		Widgets.onFilesUpdated(app, updated)
		viewModelScope.launch(Dispatchers.IO) {
			Alarms.schedule(app, updated)
		}
	}

	private fun saved(result: WriteResult): Saved = when (result) {
		is WriteResult.Written -> Saved.Done
		WriteResult.Conflict -> Saved.Conflict
		WriteResult.Locked -> Saved.Locked
		is WriteResult.Blocked -> Saved.Blocked(result.reason)
	}

	private companion object {
		const val WALK_CONCURRENCY = 4
	}
}
