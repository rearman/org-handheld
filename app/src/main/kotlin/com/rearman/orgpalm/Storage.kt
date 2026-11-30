package com.rearman.orgpalm

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.OutputStreamWriter

// A human-readable label for a picked folder URI, falling back to the raw URI if malformed.
fun Folder.displayName(): String = runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(uri)) }.getOrDefault(uri)

// The picked folders as the Storage Access Framework serves them (DESIGN.md section 3, Folders).
class Storage(private val resolver: ContentResolver, private val backupDir: File? = null) {
	// The .org files of [folder], keyed by document URI.
	fun orgFiles(folder: Folder): Map<Uri, Found> {
		val tree = Uri.parse(folder.uri)
		val found = Walk.orgFiles(DocumentsContract.getTreeDocumentId(tree), folder.recursive) { children(tree, it, folder.recursive) }
		return found.associateBy { DocumentsContract.buildDocumentUriUsingTree(tree, it.id) }
	}

	// Queries the provider's current size & last-modified stamp for a single document URI.
	fun stamp(uri: Uri): Stamp = runCatching {
		resolver.query(uri, STAMP_COLUMNS, null, null, null)?.use { c ->
			if (c.moveToFirst()) {
				val sizeCol = c.getColumnIndex(Document.COLUMN_SIZE)
				val modCol = c.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
				val size = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol) else -1L
				val modified = if (modCol >= 0 && !c.isNull(modCol)) c.getLong(modCol) else -1L
				return@runCatching Stamp(size, modified)
			}
		}
		Stamp(-1L, -1L)
	}.getOrDefault(Stamp(-1L, -1L))

	// The whole text of a document, read as UTF-8; a BOM stays in the text, where OrgDocument finds it.
	fun read(uri: Uri): String =
		(resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())).bufferedReader(Charsets.UTF_8).use { it.readText() }

	// The whole text of a document written in one stream, the old bytes truncated ("wt"), flushed &
	// synced to disk as UTF-8 (DESIGN.md section 4 rule 6). When [backupDir] is set, keeps a best-effort
	// pre-write copy in app-private cache until sync succeeds so a failed write can be recovered.
	// Callers that already read the pre-write text pass [backupText] to avoid a redundant SAF read.
	fun write(uri: Uri, text: String, backupText: String? = null) {
		val backup = backupDir?.let { File(it, "last-write-backup.org") }
		if (backup != null) {
			runCatching {
				backup.parentFile?.mkdirs()
				backup.writeText(backupText ?: read(uri), Charsets.UTF_8)
			}
		}
		val pfd = resolver.openFileDescriptor(uri, "wt") ?: throw FileNotFoundException(uri.toString())
		pfd.use {
			FileOutputStream(it.fileDescriptor).use { out ->
				val writer = OutputStreamWriter(BufferedOutputStream(out), Charsets.UTF_8)
				writer.write(text)
				writer.flush()
				out.flush()
				runCatching { out.fd.sync() }
			}
		}
		if (backup != null) runCatching { backup.delete() }
	}

	// A new, empty document named [name] in the folder [folder], or null when the provider refuses. The
	// generic type keeps the name as given, where a text type could gain a ".txt".
	fun create(folder: Folder, name: String): Uri? {
		val tree = Uri.parse(folder.uri)
		val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
		return DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
	}

	private fun children(tree: Uri, id: String, includeDirs: Boolean): List<Doc> {
		val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
		val out = ArrayList<Doc>()
		resolver.query(uri, COLUMNS, null, null, null)?.use { c ->
			val idCol = c.getColumnIndex(Document.COLUMN_DOCUMENT_ID)
			val nameCol = c.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
			val mimeCol = c.getColumnIndex(Document.COLUMN_MIME_TYPE)
			val sizeCol = c.getColumnIndex(Document.COLUMN_SIZE)
			val modCol = c.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
			if (idCol < 0) return@use
			while (c.moveToNext()) {
				val name = if (nameCol >= 0) c.getString(nameCol) ?: "" else ""
				if (name.startsWith(".")) continue
				val mime = if (mimeCol >= 0) c.getString(mimeCol) else null
				val isDir = mime == Document.MIME_TYPE_DIR
				if (isDir) {
					if (!includeDirs) continue
				} else if (!name.endsWith(".org")) {
					continue
				}
				val docId = c.getString(idCol) ?: continue
				val size = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol) else -1L
				val modified = if (modCol >= 0 && !c.isNull(modCol)) c.getLong(modCol) else -1L
				out.add(Doc(docId, name, isDir, Stamp(size, modified)))
			}
		}
		return out
	}

	private companion object {
		val COLUMNS = arrayOf(
			Document.COLUMN_DOCUMENT_ID,
			Document.COLUMN_DISPLAY_NAME,
			Document.COLUMN_MIME_TYPE,
			Document.COLUMN_SIZE,
			Document.COLUMN_LAST_MODIFIED,
		)
		val STAMP_COLUMNS = arrayOf(
			Document.COLUMN_SIZE,
			Document.COLUMN_LAST_MODIFIED,
		)
	}
}
