package com.wisetv.mobile.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisetv.mobile.L
import com.wisetv.mobile.data.CatchUp
import com.wisetv.mobile.data.db.ChannelEntity
import com.wisetv.mobile.ui.AppState
import com.wisetv.mobile.ui.CenterMessage
import com.wisetv.mobile.ui.Fmt
import com.wisetv.mobile.ui.Pal
import com.wisetv.mobile.ui.Spinner
import com.wisetv.mobile.ui.TopBar

/** Past programs of a channel that can be watched again (catch-up), newest first, by day. */
@Composable
fun CatchUpScreen(app: AppState, channelId: Long) {
    var channel by remember { mutableStateOf<ChannelEntity?>(null) }
    var rows by remember { mutableStateOf<List<CatchUp.Program>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(channelId) {
        val ch = app.g.db.channels().get(channelId) ?: return@LaunchedEffect
        channel = ch
        val pl = app.g.db.playlists().get(ch.playlistId) ?: return@LaunchedEffect
        try {
            rows = app.g.catchUp.programs(pl, ch).also { L.i("catchup list channel=${ch.name} programs=${it.size}") }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            error = e.message ?: "Your provider didn't answer"
            L.i("catchup list failed: ${e.message}")
        }
    }
    val ch = channel
    Column(Modifier.fillMaxSize().background(Pal.Bg).statusBarsPadding()) {
        TopBar(
            "Catch-up${ch?.let { " · ${it.name}" }.orEmpty()}",
            onBack = { app.nav.pop() },
            subtitle = ch?.let { "Past ${it.archiveDays} day${if (it.archiveDays == 1) "" else "s"} · tap a program to watch it from the start" },
        )
        val list = rows
        when {
            error != null -> CenterMessage("Catch-up isn't available", error)
            list == null -> Spinner(Modifier.align(Alignment.CenterHorizontally).padding(top = 60.dp))
            list.isEmpty() -> CenterMessage("No past programs", "Your provider has no past programs for this channel right now.")
            ch != null -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                itemsIndexed(list, key = { i, p -> "$i:${p.start}" }) { i, p -> // unique even if a provider repeats a start time
                    val newDay = i == 0 || Fmt.day(list[i - 1].start) != Fmt.day(p.start)
                    Column {
                        if (newDay) {
                            Text(
                                Fmt.day(p.start).uppercase(),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Pal.Accent,
                                modifier = Modifier.padding(start = 16.dp, top = if (i == 0) 4.dp else 16.dp, bottom = 4.dp),
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth().clickable { app.playCatchUp(ch, p) }.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(Fmt.time(p.start), fontSize = 13.sp, color = Pal.Muted, modifier = Modifier.width(76.dp))
                            Text(p.title, fontSize = 15.sp, color = Pal.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(
                                if (p.stop > System.currentTimeMillis()) "on now" else "${(p.stop - p.start) / 60_000} min",
                                fontSize = 12.sp,
                                color = Pal.Muted,
                            )
                        }
                    }
                }
            }
        }
    }
}
