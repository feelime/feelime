package com.feelime.ime.engine

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.feelime.ime.nativeengine.NativeSmoke
import java.io.File

/**
 * Maintenance owns process-global Rime state. Keep it apart from live sessions,
 * including when the user imports a second table during the same app lifetime.
 * Only an unstable client may call this private provider: a failed compiler
 * must not take the editor or settings down with it.
 */
class ShapeCompiler : ContentProvider() {
    override fun onCreate() = true

    @Synchronized
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        require(method == COMPILE && arg != null && arg.matches(Regex("[0-9a-f]{64}\\.yaml|flypy\\.dict\\.yaml")))
        val app = checkNotNull(context)
        val shared = checkNotNull(EngineDataStore.verifyGroup(app, "rime"))
        val root = workspace(app)
        val build = File(root, "build")
        check(root.deleteRecursively() && build.mkdirs())
        val dictionary = File(app.filesDir, "rime-flypy-source/$arg").copyTo(File(root, BaseDictFiles.FLYPY_DICT))
        dictionary.useLines { BaseDictFiles.singleFlypyWord(it) }?.let { word ->
            dictionary.appendText("\n$word\t0\t1\n")
        }
        val template = app.assets.open(BaseDictFiles.ASSETS_DEFAULT).bufferedReader().use { it.readText() }
        val config = BaseDictFiles.defaultYaml(template, listOf(BaseDictFiles.FLYPY_SCHEMA))
        File(root, BaseDictFiles.DEFAULT_FILE).writeText(config)
        File(build, BaseDictFiles.DEFAULT_FILE).writeText(config)
        app.assets.open(BaseDictFiles.ASSETS_SYMBOLS).use { input ->
            File(root, BaseDictFiles.SYMBOLS_FILE).outputStream().use { input.copyTo(it) }
        }
        // This process never opens an input session. The JNI initializer is
        // idempotent and uses the same paths on each call.
        check(NativeSmoke.rimeInitialize(File(shared, "rime").path, root.path, build.path))
        check(NativeSmoke.rimeStartMaintenance(true))
        NativeSmoke.rimeJoinMaintenance()
        return Bundle().apply { putBoolean(COMPILE, true) }
    }

    companion object {
        private const val COMPILE = "compile"
        fun workspace(context: Context) = File(context.filesDir, "shape-compiler")

        fun compile(context: Context, source: File) {
            val authority = context.packageName + ".shapecompiler"
            checkNotNull(context.contentResolver.acquireUnstableContentProviderClient(authority)).use {
                check(it.call(COMPILE, source.name, null)?.getBoolean(COMPILE) == true)
            }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
