package com.wisetv.mobile.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisetv.mobile.L
import com.wisetv.mobile.data.BackupFile
import com.wisetv.mobile.data.BackupManager
import com.wisetv.mobile.ui.AppState
import com.wisetv.mobile.ui.BusyDialog
import com.wisetv.mobile.ui.Fmt
import com.wisetv.mobile.ui.Pal
import com.wisetv.mobile.ui.Screen
import com.wisetv.mobile.ui.Section
import com.wisetv.mobile.ui.SectionHeader
import com.wisetv.mobile.ui.TopBar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saves a backup with Android's file picker (on the phone, Google Drive, ...) or restores one from there. */
@Composable
fun BackupScreen(app: AppState) {
    val g = app.g
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by g.backup.state.collectAsState()
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf<String?>(null) }
    var saveNote by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var restoreProblem by remember { mutableStateOf<String?>(null) }
    /** A chosen backup, until it's restored. */
    var loaded by remember { mutableStateOf<BackupFile.Backup?>(null) }

    fun work(text: String, onError: (String) -> Unit, block: suspend () -> Unit) {
        busy = text
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                L.i("backup problem: $e")
                onError(e.message ?: "Something went wrong.")
            } finally {
                busy = null
            }
        }
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = g.backup.waiting
        g.backup.waiting = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (text == null) {
            // Android closed WiseTV while the file picker was open, and the prepared backup with it.
            saveNote = false to "The backup wasn't saved. Please try again."
            return@rememberLauncherForActivityResult
        }
        work("Saving\u2026", { saveNote = false to "The backup couldn't be saved: $it" }) {
            withContext(Dispatchers.IO) { writeText(ctx, uri, text) }
            saveNote = true to if (BackupFile.read(text).locked != null) "Backup saved, with your logins locked in it."
            else "Backup saved, without your logins."
            L.i("backup saved")
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        work("Opening\u2026", { restoreProblem = it }) {
            loaded = withContext(Dispatchers.IO) { BackupFile.read(readText(ctx, uri)) }
            L.i("backup opened from=${loaded?.device}")
        }
    }
    val noPicker = "This phone has no app for choosing files."

    Column(Modifier.fillMaxSize().background(Pal.Bg).statusBarsPadding().imePadding()) {
        TopBar("Back up and restore", onBack = { app.nav.pop() })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            SectionHeader("Save a backup")
            Column(Modifier.padding(horizontal = 16.dp)) {
                Note("Saves your playlists, favorites, hidden groups and settings in a file. Your Plex sign-in isn't included. It also works in WiseTV on a Fire TV or PC.")
                Field("Backup password (optional)", password, { password = it; saveNote = null })
                Note("With a password, your playlist logins are saved too, locked with it. Without one they're left out, and you type them again when you restore. WiseTV can't recover a forgotten backup password.")
                MainButton("Save a backup") {
                    saveNote = null
                    work("Making the backup\u2026", { saveNote = false to it }) {
                        g.backup.waiting = g.backup.make(password)
                        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                        try {
                            save.launch("WiseTV-backup-$day.json")
                        } catch (e: ActivityNotFoundException) {
                            saveNote = false to noPicker
                        }
                    }
                }
                saveNote?.let { (ok, text) -> Text(text, fontSize = 14.sp, color = if (ok) Pal.Good else Pal.Warn, modifier = Modifier.padding(top = 10.dp)) }
            }
            Spacer(Modifier.height(16.dp))
            SectionHeader("Restore a backup")
            Column(Modifier.padding(horizontal = 16.dp)) {
                Note("From this phone, or from WiseTV on a Fire TV or PC. Favorites and hidden groups of the playlists in the backup are replaced by the saved ones. Everything else stays.")
                MainButton("Choose a backup file") {
                    restoreProblem = null
                    try {
                        open.launch(arrayOf("*/*"))
                    } catch (e: ActivityNotFoundException) {
                        restoreProblem = noPicker
                    }
                }
                restoreProblem?.let { Text(it, fontSize = 14.sp, color = Pal.Warn, modifier = Modifier.padding(top = 10.dp)) }
            }
        }
    }

    loaded?.let { b ->
        if (b.locked != null) UnlockDialog(b, onOpened = { loaded = it }, onDismiss = { loaded = null })
        else RestoreDialog(app, b, onDismiss = { loaded = null })
    }
    busy?.let { BusyDialog(it) }

    when (val st = state) {
        BackupManager.State.Idle -> Unit
        is BackupManager.State.Working -> BusyDialog(st.text, "Large playlists can take a minute.")
        is BackupManager.State.Done -> {
            LaunchedEffect(st) { app.favoriteChanges.clear() }
            fun close() {
                g.backup.state.value = BackupManager.State.Idle
                if (st.watch != null) {
                    app.setActivePlaylist(st.watch)
                    app.nav.resetTo(Screen.Main(Section.LIVE))
                }
            }
            AlertDialog(
                onDismissRequest = { close() },
                containerColor = Pal.Panel2,
                title = { Text(if (st.ok) "Backup restored" else "Nothing was restored") },
                text = {
                    Column {
                        Text(st.summary, color = Pal.Text)
                        st.notes.forEach { Text(it, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
                        if (st.ok) Text("The TV guide loads in the background.", fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                    }
                },
                confirmButton = { TextButton(onClick = { close() }) { Text(if (st.watch != null) "Go to Live TV" else "OK", color = Pal.Accent) } },
            )
        }
    }
}

/** Asks for the password a backup's logins are locked with. */
@Composable
private fun UnlockDialog(b: BackupFile.Backup, onOpened: (BackupFile.Backup) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Panel2,
        title = { Text("Backup password") },
        text = {
            Column {
                Text(from(b))
                Field("Password", password, { password = it; problem = null })
                problem?.let { Text(it, fontSize = 13.sp, color = Pal.Warn) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = password.isNotBlank() && !checking,
                onClick = {
                    checking = true
                    scope.launch {
                        try {
                            onOpened(withContext(Dispatchers.Default) { BackupFile.unlock(b, password) })
                        } catch (e: BackupFile.Problem) {
                            problem = e.message
                        } finally {
                            checking = false
                        }
                    }
                },
            ) { Text(if (checking) "Checking\u2026" else "Continue", color = Pal.Accent) }
        },
        dismissButton = { TextButton(onClick = { onOpened(b.copy(locked = null)) }) { Text("Skip the logins", color = Pal.Muted) } },
    )
}

/** Says what's in the backup, asks for logins it came without, and starts. */
@Composable
private fun RestoreDialog(app: AppState, b: BackupFile.Backup, onDismiss: () -> Unit) {
    var missing by remember(b) { mutableStateOf<List<Int>?>(null) }
    val users = remember(b) { mutableStateMapOf<Int, String>() }
    val passwords = remember(b) { mutableStateMapOf<Int, String>() }
    val links = remember(b) { mutableStateMapOf<Int, String>() }
    LaunchedEffect(b) { missing = app.g.backup.needLogin(b) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Panel2,
        title = { Text("Restore this backup?") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(from(b))
                if (!missing.isNullOrEmpty()) {
                    Text("It came without some logins. Type them here, or leave one empty to skip that playlist.", modifier = Modifier.padding(vertical = 8.dp))
                }
                missing?.forEach { i ->
                    val p = b.playlists[i]
                    if (p.type == BackupFile.XTREAM) {
                        Field("${p.name}: username", users[i].orEmpty(), { users[i] = it })
                        Field("${p.name}: password", passwords[i].orEmpty(), { passwords[i] = it }, secret = true)
                    } else {
                        Field("${p.name}: M3U link", links[i].orEmpty(), { links[i] = it }, multiline = true)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = missing != null,
                onClick = {
                    val typed = missing.orEmpty().mapNotNull { i ->
                        val user = users[i].orEmpty().trim()
                        val link = links[i].orEmpty().trim()
                        when {
                            user.isNotEmpty() -> i to BackupFile.Login(username = user, password = passwords[i].orEmpty().trim())
                            link.isNotEmpty() -> i to BackupFile.Login(url = link)
                            else -> null
                        }
                    }.toMap()
                    onDismiss()
                    app.g.backup.startRestore(b, typed)
                },
            ) { Text("Restore", color = Pal.Accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Pal.Muted) } },
    )
}

private fun from(b: BackupFile.Backup) = "From ${b.device}, ${Fmt.date(b.created)}: ${BackupFile.contents(b)}."

@Composable
private fun Note(text: String) = Text(text, fontSize = 13.sp, color = Pal.Muted, modifier = Modifier.padding(vertical = 6.dp))

@Composable
private fun MainButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = Pal.Accent, contentColor = Color.Black),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(50.dp),
    ) { Text(text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp) }
}

private fun writeText(ctx: Context, uri: Uri, text: String) {
    // "wt": a longer file that was there before is cut to the new length.
    val out = ctx.contentResolver.openOutputStream(uri, "wt") ?: throw BackupFile.Problem("That place can't be written to.")
    out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
}

private fun readText(ctx: Context, uri: Uri): String {
    val input = ctx.contentResolver.openInputStream(uri) ?: throw BackupFile.Problem("That file can't be opened.")
    val bytes = input.use {
        val buf = java.io.ByteArrayOutputStream()
        val part = ByteArray(64 * 1024)
        while (true) {
            val n = it.read(part)
            if (n < 0) break
            buf.write(part, 0, n)
            if (buf.size() > BackupFile.MAX_BYTES) throw BackupFile.Problem("That file is too big to be a WiseTV backup.")
        }
        buf.toByteArray()
    }
    return String(bytes, Charsets.UTF_8)
}
