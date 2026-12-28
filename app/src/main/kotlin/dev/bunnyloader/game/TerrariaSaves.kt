package dev.bunnyloader.game

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract as Docs

internal object TerrariaSaves {
    private const val AUTHORITY = GameInstall.PACKAGE + ".documents"
    private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION

    fun folders(context: Context): List<Uri> = context.contentResolver.persistedUriPermissions
        .filter { it.isReadPermission && it.uri.authority == AUTHORITY && Docs.isTreeUri(it.uri) }
        .map { it.uri }

    fun kind(tree: Uri): SaveFiles.Kind? {
        if (tree.authority != AUTHORITY || !Docs.isTreeUri(tree)) return null
        val name = Docs.getTreeDocumentId(tree).substringAfterLast(':').trim('/').substringAfterLast('/')
        return SaveFiles.Kind.values().firstOrNull { it.dir == name }
    }

    fun forget(context: Context, uri: Uri) {
        context.contentResolver.releasePersistableUriPermission(uri, READ)
    }

    private class Entry(val id: String, val name: String, val directory: Boolean)

    fun copy(context: Context, tree: Uri): Report? {
        val kind = kind(tree) ?: return null
        val resolver = context.contentResolver
        fun children(id: String): List<Entry> {
            val uri = Docs.buildChildDocumentsUriUsingTree(tree, id)
            val columns = arrayOf(Docs.Document.COLUMN_DOCUMENT_ID, Docs.Document.COLUMN_DISPLAY_NAME,
                Docs.Document.COLUMN_MIME_TYPE)
            return checkNotNull(resolver.query(uri, columns, null, null, null)).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(Entry(cursor.getString(0), cursor.getString(1),
                            cursor.getString(2) == Docs.Document.MIME_TYPE_DIR))
                    }
                }
            }
        }
        fun picked(file: Entry) = SaveFiles.Picked(file.name) {
            resolver.openInputStream(Docs.buildDocumentUriUsingTree(tree, file.id))
        }
        val files = children(Docs.getTreeDocumentId(tree))
        val dirs = files.filter { it.directory }.associateBy { it.name }
        val base = checkNotNull(context.getExternalFilesDir(null)?.parentFile)
        val siblings = files.filterNot { it.directory }.map(::picked)
        val missing = mutableListOf<String>()
        val results = siblings.filter { it.name.endsWith(kind.ext, true) }.map { file ->
            val folder = if (kind == SaveFiles.Kind.PLAYER) dirs[file.name.dropLast(kind.ext.length)] else null
            runCatching {
                val maps = folder?.let { children(it.id) }.orEmpty()
                    .filter { !it.directory && SaveArchive.isMap(it.name) }.map(::picked)
                SaveFiles.copyFromGame(base, kind, file, maps, siblings)
            }.recoverCatching { error ->
                if (folder == null || error !is SecurityException) throw error
                val name = SaveFiles.copyFromGame(base, kind, file, emptyList(), siblings)
                missing += file.name
                name
            }
        }
        runCatching { resolver.takePersistableUriPermission(tree, READ) }
        return Report(results, missing)
    }

    class Report(val saves: List<Result<String?>>, val missingMaps: List<String>)
}
