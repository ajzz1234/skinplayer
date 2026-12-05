package com.ajzz.skinplayer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.ajzz.skinplayer.floating.FloatingPlayerService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.delay
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ajzz.skinplayer.ui.RemoteImage
import com.ajzz.skinplayer.ui.SkinCanvas
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val model = (application as SkinApp).model
        setContent { SkinPlayerApp(model) }
    }
}

@Composable
fun SkinPlayerApp(app: AppModel) {
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        app.restore()
        app.refreshCatalog()
    }
    MaterialTheme(colorScheme = darkColorScheme()) {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    listOf("Player" to "▶", "Skins" to "◈", "Music" to "♪", "Stream" to "☁").forEachIndexed { i, (label, glyph) ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i },
                            icon = { Text(glyph) },
                            label = { Text(label) },
                        )
                    }
                }
            }
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                when (tab) {
                    0 -> PlayerScreen(app, { tab = 1 }, { tab = 3 })
                    1 -> SkinsScreen(app) { tab = 0 }
                    2 -> MusicScreen(app) { tab = 0 }
                    else -> StreamScreen(app) { tab = 0 }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Player

@Composable
fun PlayerScreen(app: AppModel, openSkins: () -> Unit, openStream: () -> Unit) {
    val rt = app.runtime
    val ctx = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
                // not every provider offers persistable access; playback still works for now
            }
            app.openPicked(uri)
        }
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (Settings.canDrawOverlays(ctx)) FloatingPlayerService.start(ctx)
    }
    LaunchedEffect(app.fileRequestPending) {
        if (app.fileRequestPending) {
            app.consumeFileRequest() // one picker per request, never again when this screen is re-shown
            // a request made a while ago (e.g. from the widget while the app was closed) is stale
            if (android.os.SystemClock.uptimeMillis() - app.fileRequestAt < 3000) picker.launch(arrayOf("audio/*", "video/*"))
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (rt == null) {
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("No skin loaded", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Pick one from the website's list — Alienware Teleport, Invader, Darkstar and ~120 more.",
                    modifier = Modifier.padding(vertical = 12.dp),
                )
                Button(onClick = openSkins) { Text("Browse skins") }
            }
        } else {
            val openNow = rt.openVersion // read so the chips refresh when windows open or close
            if (rt.viewDefs.size > 1 || rt.isEmpty) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (openNow >= 0) {
                        rt.viewDefs.forEach { d ->
                            FilterChip(
                                selected = rt.isOpen(d.id),
                                onClick = { rt.toggle(d.id) },
                                label = { Text(d.label) },
                            )
                        }
                    }
                    if (rt.isEmpty) Button(onClick = { rt.restart() }) { Text("Restart skin") }
                    FilterChip(
                        selected = app.player.streaming,
                        onClick = {
                            if (!app.player.streaming && !app.player.external.hasAccess()) openStream()
                            else app.player.setStreaming(!app.player.streaming)
                        },
                        label = { Text("Streaming") },
                    )
                    FilterChip(
                        selected = FloatingPlayerService.running,
                        onClick = {
                            if (FloatingPlayerService.running) FloatingPlayerService.stop(ctx)
                            else if (!Settings.canDrawOverlays(ctx)) {
                                ctx.startActivity(
                                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            } else if (Build.VERSION.SDK_INT >= 33 &&
                                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                            ) {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else FloatingPlayerService.start(ctx)
                        },
                        label = { Text("Floating") },
                    )
                }
            }
            SkinCanvas(rt, Modifier.weight(1f).fillMaxWidth())
        }

        app.message?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp))
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { app.player.previous() }) { Text("⏮") }
            TextButton(onClick = { if (app.player.playing) app.player.pause() else app.player.play() }) {
                Text(if (app.player.playing) "⏸" else "▶")
            }
            TextButton(onClick = { app.player.next() }) { Text("⏭") }
            Text(
                app.player.nowTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
        }
    }
}

// ---------------------------------------------------------------- Skins (the website's list)

@Composable
fun SkinsScreen(app: AppModel, onApplied: () -> Unit) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    val shown = remember(app.catalog, query) {
        app.catalog.filter { it.name.contains(query, ignoreCase = true) }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch { app.importSkins(uris) }
    }
    Column(Modifier.fillMaxSize()) {
        OutlinedButton(
            onClick = { importer.launch(arrayOf("*/*")) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        ) { Text("Import .wmz skins from SD card / storage") }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search ${app.catalog.size} skins") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(8.dp),
        )
        if (app.catalogStatus.isNotEmpty()) {
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(app.catalogStatus, modifier = Modifier.weight(1f))
                TextButton(onClick = { scope.launch { app.refreshCatalog() } }) { Text("Retry") }
            }
        }
        app.message?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp))
        }
        val imported = app.importedFiles()
        LazyColumn(Modifier.fillMaxSize()) {
            if (imported.isNotEmpty()) {
                item { Text("Imported skins", modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.titleSmall) }
                items(imported, key = { "imp:" + it.name }) { f ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(f.nameWithoutExtension, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Button(onClick = {
                            scope.launch {
                                app.apply(f)
                                if (app.runtime != null) onApplied()
                            }
                        }) { Text(if (app.appliedFile == f.name) "Applied" else "Apply") }
                        TextButton(onClick = { app.deleteFile(f) }) { Text("Remove") }
                    }
                    HorizontalDivider()
                }
                item { Text("Website skins", modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.titleSmall) }
            }
            items(shown, key = { it.wmzUrl }) { e ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(width = 120.dp, height = 80.dp)) {
                        RemoteImage(e.previewUrl, Modifier.fillMaxSize())
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(e.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val p = app.progress[e.fileName]
                        if (p != null) {
                            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                        }
                    }
                    when {
                        app.progress[e.fileName] != null -> Text("…")
                        app.isDownloaded(e) -> Column(horizontalAlignment = Alignment.End) {
                            Button(onClick = {
                                scope.launch {
                                    app.apply(app.file(e))
                                    if (app.runtime != null) onApplied()
                                }
                            }) { Text(if (app.appliedFile == e.fileName) "Applied" else "Apply") }
                            TextButton(onClick = { app.deleteSkin(e) }) { Text("Remove") }
                        }
                        else -> OutlinedButton(onClick = {
                            scope.launch {
                                app.download(e)
                                if (app.isDownloaded(e)) {
                                    app.apply(app.file(e))
                                    if (app.runtime != null) onApplied()
                                }
                            }
                        }) { Text("Download") }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

// ---------------------------------------------------------------- Music

@Composable
fun MusicScreen(app: AppModel, onPlay: () -> Unit) {
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) app.loadTracks()
    }
    Column(Modifier.fillMaxSize()) {
        if (app.tracks.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("No music loaded yet")
                Button(onClick = { launcher.launch(permission) }, modifier = Modifier.padding(top = 12.dp)) {
                    Text("Allow access to your music")
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                itemsIndexed(app.tracks) { i, t ->
                    Column(
                        Modifier.fillMaxWidth().clickable {
                            app.playFrom(i)
                            onPlay()
                        }.padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            t.artist,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Streaming apps

@Composable
fun StreamScreen(app: AppModel, onUse: () -> Unit) {
    val ctx = LocalContext.current
    val p = app.player
    val ext = p.external
    var access by remember { mutableStateOf(ext.hasAccess()) }
    LaunchedEffect(Unit) {
        while (true) {
            access = ext.hasAccess()
            if (access) ext.refresh()
            delay(1500)
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Streaming through your skin", style = MaterialTheme.typography.titleLarge)
        Text(
            "Spotify, YouTube Music, JioSaavn and other streaming apps keep playing the sound. " +
                "Your skin shows the current song and its buttons, seek bar and volume control the app."
        )
        if (!access) {
            Text("Step 1: allow notification access for Skin Player so it can see and control the media player of those apps.")
            Button(onClick = {
                ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("Grant notification access") }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Control streaming apps from the skin", Modifier.weight(1f))
                Switch(checked = p.streaming, onCheckedChange = { p.setStreaming(it) })
            }
            Text("Follow:", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = ext.preferred == null,
                    onClick = { ext.preferred = null; ext.refresh() },
                    label = { Text("Whatever is playing") },
                )
                ext.installed().forEach { a ->
                    FilterChip(
                        selected = ext.preferred == a.pkg,
                        onClick = { ext.preferred = a.pkg; ext.refresh() },
                        label = { Text(a.name) },
                    )
                }
            }
            Text("Open an app to start a song:", style = MaterialTheme.typography.titleSmall)
            val apps = ext.installed()
            if (apps.isEmpty()) Text("No supported streaming app found on this phone.")
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                apps.forEach { a ->
                    OutlinedButton(onClick = { ext.launchIntent(a.pkg)?.let { ctx.startActivity(it) } }) { Text(a.name) }
                }
            }
            val c = ext.controller
            Text("Now playing", style = MaterialTheme.typography.titleSmall)
            if (c == null) {
                Text("Nothing detected yet. Start a song in the streaming app.")
            } else {
                val md = c.metadata
                Text((md?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE) ?: "Unknown") +
                    (md?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST)?.let { " — $it" } ?: ""))
                val label = ext.known.firstOrNull { it.pkg == c.packageName }?.name ?: c.packageName
                Text("from $label · ${p.statusText}", style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = { p.setStreaming(true); onUse() }, enabled = ext.controller != null || !p.streaming) {
                Text("Use in skin")
            }
        }
    }
}
