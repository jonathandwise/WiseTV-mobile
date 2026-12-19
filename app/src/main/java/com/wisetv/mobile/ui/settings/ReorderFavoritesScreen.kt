package com.wisetv.mobile.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.room.withTransaction
import com.wisetv.mobile.L
import com.wisetv.mobile.data.db.ChannelEntity
import com.wisetv.mobile.ui.AppState
import com.wisetv.mobile.ui.CenterMessage
import com.wisetv.mobile.ui.Pal
import com.wisetv.mobile.ui.TopBar
import com.wisetv.mobile.ui.live.ChannelLogo
import kotlinx.coroutines.launch

private val ROW = 60.dp

/** The order of a playlist's favorite channels: drag a channel by its handle. Saved when it's let go. */
@Composable
fun ReorderFavoritesScreen(app: AppState, pid: Long) {
    val g = app.g
    val listState = rememberLazyListState()
    val rowPx = with(LocalDensity.current) { ROW.toPx() }
    val edgePx = with(LocalDensity.current) { 72.dp.toPx() }
    var list by remember { mutableStateOf<List<ChannelEntity>?>(null) }
    /** The channel being dragged, and how far it is from its place in the list. */
    var held by remember { mutableStateOf<Long?>(null) }
    var shift by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(pid) { list = g.db.channels().favoritesOnce(pid) }

    /** Moves the held channel [by] pixels, changing places with its neighbors on the way. */
    fun drag(by: Float) {
        val id = held ?: return
        var l = list ?: return
        var at = l.indexOfFirst { it.id == id }
        if (at < 0) return
        var off = shift + by
        while (off > rowPx / 2 && at < l.lastIndex) {
            l = l.toMutableList().apply { add(at + 1, removeAt(at)) }
            at++
            off -= rowPx
        }
        while (off < -rowPx / 2 && at > 0) {
            l = l.toMutableList().apply { add(at - 1, removeAt(at)) }
            at--
            off += rowPx
        }
        if (l !== list) {
            // Without this the list would scroll along with the row that was at its top.
            listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
            list = l
        }
        // At either end the row stays in its place instead of leaving the list.
        shift = when (at) {
            0 -> off.coerceAtLeast(0f)
            l.lastIndex -> off.coerceAtMost(0f)
            else -> off
        }
    }

    fun drop() {
        held = null
        shift = 0f
        val l = list ?: return
        // Not tied to this screen: going straight back mustn't lose the new order.
        app.scope.launch {
            g.db.withTransaction { l.forEachIndexed { i, c -> g.db.channels().setFavOrder(c.id, i + 1) } }
            L.i("favorites reordered: ${l.joinToString(", ") { it.name }.take(200)}")
        }
    }

    // Held near the top or bottom, the list scrolls by itself.
    LaunchedEffect(held) {
        val id = held ?: return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            val info = listState.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.key == id } ?: continue
            val top = item.offset + shift
            val speed = when {
                top < info.viewportStartOffset + edgePx / 2 -> -rowPx / 8
                top + item.size > info.viewportEndOffset - edgePx / 2 -> rowPx / 8
                else -> 0f
            }
            if (speed != 0f) {
                val moved = listState.scrollBy(speed)
                if (moved != 0f) drag(moved)
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Pal.Bg).statusBarsPadding()) {
        TopBar("Order of favorites", onBack = { app.nav.pop() }, subtitle = "Drag a channel by its handle to move it")
        val all = list ?: return@Column
        if (all.isEmpty()) {
            CenterMessage("No favorite channels yet", "Press and hold a channel in Live TV, then choose Add to favorites.")
            return@Column
        }
        LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
            itemsIndexed(all, key = { _, c -> c.id }) { i, c ->
                val mine = c.id == held
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(ROW)
                        .zIndex(if (mine) 1f else 0f)
                        .graphicsLayer { translationY = if (mine) shift else 0f }
                        .background(if (mine) Pal.Panel3 else Pal.Bg)
                        .padding(start = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${i + 1}", fontSize = 13.sp, color = Pal.Muted, modifier = Modifier.width(32.dp))
                    ChannelLogo(c.logo, c.number, Modifier.width(52.dp).height(36.dp))
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        Text(c.name, fontSize = 15.sp, color = Pal.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(c.groupName, fontSize = 12.sp, color = Pal.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Box(
                        Modifier
                            .width(64.dp)
                            .fillMaxHeight()
                            .pointerInput(c.id) {
                                detectDragGestures(
                                    onDragStart = { held = c.id; shift = 0f },
                                    onDragEnd = { drop() },
                                    onDragCancel = { drop() },
                                ) { change, amount ->
                                    change.consume()
                                    drag(amount.y)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.DragHandle, "Move ${c.name}", tint = if (mine) Pal.Accent else Pal.Muted) }
                }
            }
        }
    }
}
