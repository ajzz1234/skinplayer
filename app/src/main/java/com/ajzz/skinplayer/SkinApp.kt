package com.ajzz.skinplayer

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ajzz.skinplayer.catalog.Catalog
import com.ajzz.skinplayer.catalog.SkinEntry
import com.ajzz.skinplayer.player.Library
import com.ajzz.skinplayer.player.PlayerController
import com.ajzz.skinplayer.player.Track
import android.net.Uri
import android.provider.OpenableColumns
import com.ajzz.skinplayer.widget.SkinWidgetProvider
import com.ajzz.skinplayer.skin.SkinPackage
import com.ajzz.skinplayer.skin.SkinServices
import com.ajzz.skinplayer.skin.SkinSound
import com.ajzz.skinplayer.skin.SkinRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Application-scoped so playback and the loaded skin survive folding/unfolding the phone. */
class SkinApp : Application() {
    lateinit var model: AppModel
        private set

    override fun onCreate() {
        super.onCreate()
        model = AppModel(this)
        model.player.onStateChanged = { SkinWidgetProvider.refreshAll(this) }
    }
}

class AppModel(private val app: Application) {
    val player = PlayerController(app)
    private val prefs = app.getSharedPreferences("skinplayer", Context.MODE_PRIVATE)
    val skinsDir = File(app.filesDir, "skins").apply { mkdirs() }
    private val skinPrefs = app.getSharedPreferences("skinprefs", Context.MODE_PRIVATE)
    private val sound = SkinSound(app.cacheDir)

    /** True when a skin asked the user to pick a media file (theme.openDialog); cleared once the picker is shown. */
    var fileRequestPending by mutableStateOf(false)
        private set

    var fileRequestAt = 0L
        private set

    fun consumeFileRequest() {
        fileRequestPending = false
    }

    private val services = object : SkinServices {
        override fun playSound(name: String, bytes: ByteArray) = sound.play(name, bytes)
        override fun openFileDialog() {
            fileRequestAt = android.os.SystemClock.uptimeMillis()
            fileRequestPending = true
        }
        override fun loadPref(skin: String, key: String): String? = skinPrefs.getString("$skin/$key", null)
        override fun savePref(skin: String, key: String, value: String) {
            skinPrefs.edit().putString("$skin/$key", value).apply()
        }
    }

    fun openPicked(uri: Uri) {
        player.openUri(uri)
    }

    var tracks by mutableStateOf<List<Track>>(emptyList())
        private set
    var catalog by mutableStateOf<List<SkinEntry>>(emptyList())
        private set
    var catalogStatus by mutableStateOf("")
        private set
    var runtime by mutableStateOf<SkinRuntime?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    val progress = mutableStateMapOf<String, Float>()
    var appliedFile by mutableStateOf<String?>(null)
        private set

    /** Bumped whenever a skin file is added or removed so the list recomposes. */
    private var filesVersion by mutableIntStateOf(0)

    fun file(e: SkinEntry) = File(skinsDir, e.fileName)
    fun isDownloaded(e: SkinEntry): Boolean {
        filesVersion // read for recomposition
        return file(e).exists()
    }

    /** Loads the last applied skin synchronously if nothing is running yet (used by the widget and floating window). */
    fun ensureRuntime(): SkinRuntime? {
        runtime?.let { return it }
        val last = prefs.getString("skin", null) ?: return null
        val f = File(skinsDir, last)
        if (!f.exists()) return null
        return try {
            SkinRuntime(SkinPackage.load(f), player, services).also {
                it.start()
                runtime = it
                appliedFile = f.name
            }
        } catch (e: Throwable) {
            null
        }
    }

    /** Skins copied from storage that aren't in the website list. */
    fun importedFiles(): List<File> {
        filesVersion // read for recomposition
        val known = catalog.map { it.fileName }.toSet()
        return (skinsDir.listFiles() ?: emptyArray())
            .filter { (it.name.endsWith(".wmz", true) || it.name.endsWith(".zip", true)) && it.name !in known }
            .sortedBy { it.name.lowercase() }
    }

    suspend fun importSkins(uris: List<Uri>): Int {
        var n = 0
        withContext(Dispatchers.IO) {
            for (u in uris) {
                try {
                    var name: String? = null
                    app.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) name = c.getString(0)
                    }
                    val safe = File(name ?: u.lastPathSegment ?: continue).name
                    if (!safe.endsWith(".wmz", true) && !safe.endsWith(".zip", true)) continue
                    app.contentResolver.openInputStream(u)?.use { input ->
                        File(skinsDir, safe).outputStream().use { input.copyTo(it) }
                    } ?: continue
                    n++
                } catch (e: Exception) {
                    // skip unreadable files
                }
            }
        }
        filesVersion++
        message = if (n == 0) "No .wmz skin files were imported" else null
        return n
    }

    fun deleteFile(f: File) {
        f.delete()
        filesVersion++
        if (appliedFile == f.name) {
            runtime = null
            appliedFile = null
        }
    }

    suspend fun restore() {
        val last = prefs.getString("skin", null)
        if (last != null && runtime == null) {
            val f = File(skinsDir, last)
            if (f.exists()) apply(f)
        }
        loadTracks()
    }

    suspend fun refreshCatalog() {
        catalogStatus = "Loading skin list…"
        catalogStatus = try {
            catalog = Catalog.fetch(File(app.cacheDir, "catalog.html"))
            ""
        } catch (e: Exception) {
            "Couldn't load the skin list: ${e.message}"
        }
    }

    suspend fun download(e: SkinEntry) {
        progress[e.fileName] = 0f
        try {
            Catalog.download(e.wmzUrl, file(e)) { progress[e.fileName] = it }
        } catch (ex: Exception) {
            message = "Download failed for ${e.name}: ${ex.message}"
        } finally {
            progress.remove(e.fileName)
            filesVersion++
        }
    }

    suspend fun apply(file: File) {
        try {
            val pkg = withContext(Dispatchers.Default) { SkinPackage.load(file) }
            sound.stopAll()
            runtime = SkinRuntime(pkg, player, services).also { it.start() } // scripts run on the main thread
            appliedFile = file.name
            prefs.edit().putString("skin", file.name).apply()
            message = null
            SkinWidgetProvider.refreshAll(app)
        } catch (e: Throwable) {
            message = "Couldn't open ${file.name}: ${e.message}"
        }
    }

    fun deleteSkin(e: SkinEntry) {
        file(e).delete()
        filesVersion++
        if (appliedFile == e.fileName) {
            runtime = null
            appliedFile = null
        }
    }

    fun loadTracks() {
        try {
            tracks = Library.load(app)
            if (tracks.isNotEmpty() && player.tracks.isEmpty()) player.setQueue(tracks)
        } catch (e: SecurityException) {
            // permission not granted yet
        }
    }

    fun playFrom(index: Int) = player.setQueue(tracks, index, autoplay = true)
}
