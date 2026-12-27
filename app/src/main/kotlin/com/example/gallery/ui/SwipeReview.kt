package com.example.gallery.ui

import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gallery.android.MediaStorePhotoStore
import com.example.gallery.android.ReviewPrefs
import com.example.gallery.android.TrashCoordinator
import com.example.gallery.review.Decision
import com.example.gallery.review.ReviewSession
import com.example.gallery.server.Photo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private val TrashRed = Color(0xFFE5484D)
private val KeepGreen = Color(0xFF2E9E5B)
private const val PREVIEW_SIZE = 1600

private data class AlbumChoice(val bucket: String, val count: Int)

/**
 * Swipe review on the phone itself: pick an album, then go through its photos one at a time.
 * Swipe left = mark for trash, right = keep. Nothing is trashed until Finish, and then Android asks
 * for confirmation through the same system dialog the web dashboard uses.
 */
@Composable
fun SwipeReviewFlow(onClose: () -> Unit) {
    val context = LocalContext.current
    val store = remember { MediaStorePhotoStore(context) }
    val prefs = remember { ReviewPrefs(context) }
    var photos by remember { mutableStateOf<List<Photo>?>(null) }
    var kept by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var started by remember { mutableStateOf(false) }
    var bucket by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val all = store.loadAll()
            val keptIds = prefs.kept()
            photos = all
            kept = keptIds
        }
    }

    val loaded = photos
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        when {
            loaded == null -> {
                BackHandler(onBack = onClose)
                Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            !started -> AlbumChooser(
                photos = loaded,
                kept = kept,
                onPick = { picked ->
                    bucket = picked
                    started = true
                },
                onClose = onClose,
            )
            else -> {
                val queue = remember(loaded, bucket) {
                    loaded
                        .filter { it.id !in kept && (bucket == null || it.bucket == bucket) }
                        .sortedByDescending { it.dateTaken }
                }
                ReviewScreen(
                    queue = queue,
                    store = store,
                    prefs = prefs,
                    onClose = onClose,
                )
            }
        }
    }
}

@Composable
private fun AlbumChooser(photos: List<Photo>, kept: Set<Long>, onPick: (String?) -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val left = remember(photos, kept) { photos.filter { it.id !in kept } }
    val albums = remember(left) {
        left.groupBy { it.bucket }.map { AlbumChoice(it.key, it.value.size) }.sortedByDescending { it.count }
    }
    Column(
        Modifier.systemBarsPadding().fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "Swipe review",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClose) { Text("Close") }
        }
        Text(
            "Pick an album. Swipe left to mark a photo for the trash, right to keep it. " +
                "Nothing is moved until you tap Finish.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp, bottom = 14.dp),
        )
        if (left.isEmpty()) {
            Text("Every photo has been kept already.", style = MaterialTheme.typography.bodyLarge)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    AlbumRow("All photos", left.size) { onPick(null) }
                }
                items(albums) { album ->
                    AlbumRow(album.bucket.ifBlank { "Other" }, album.count) { onPick(album.bucket) }
                }
            }
        }
    }
}

@Composable
private fun AlbumRow(name: String, count: Int, onClick: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(
                "%,d".format(count),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ReviewScreen(queue: List<Photo>, store: MediaStorePhotoStore, prefs: ReviewPrefs, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val byId = remember(queue) { queue.associateBy { it.id } }
    val session = remember(queue) { ReviewSession(queue.map { it.id }) }
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_VARIABLE") val observe = tick // re-read the session after every change

    var confirmFinish by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf(false) }
    var flying by remember { mutableStateOf(false) }
    var widthPx by remember { mutableFloatStateOf(1f) }
    val offsetX = remember { Animatable(0f) }

    val current = session.current?.let { byId[it] }
    val queued = session.trashQueue.size

    val cache = remember { LruCache<Long, ImageBitmap>(6) }
    var bitmap by remember(current?.id) { mutableStateOf(current?.let { cache.get(it.id) }) }
    LaunchedEffect(current?.id) {
        val id = current?.id ?: return@LaunchedEffect
        if (cache.get(id) == null) {
            val loaded = withContext(Dispatchers.IO) { store.loadPreview(id, PREVIEW_SIZE)?.asImageBitmap() }
            if (loaded != null) cache.put(id, loaded)
        }
        bitmap = cache.get(id)
        val next = session.upcoming
        if (next != null && cache.get(next) == null) {
            val preloaded = withContext(Dispatchers.IO) { store.loadPreview(next, PREVIEW_SIZE)?.asImageBitmap() }
            if (preloaded != null) cache.put(next, preloaded)
        }
    }

    val decide: (Decision) -> Unit = { decision ->
        if (!flying && session.current != null) {
            flying = true
            scope.launch {
                val target = if (decision == Decision.TRASH) -widthPx * 1.3f else widthPx * 1.3f
                offsetX.animateTo(target, tween(180))
                val id = session.decide(decision)
                if (id != null && decision == Decision.KEEP) prefs.markKept(id)
                offsetX.snapTo(0f)
                tick++
                flying = false
            }
        }
    }
    val undo: () -> Unit = {
        if (!flying) {
            val undone = session.undo()
            if (undone != null && undone.second == Decision.KEEP) prefs.unmarkKept(undone.first)
            tick++
        }
    }
    val requestClose: () -> Unit = {
        if (session.trashQueue.isNotEmpty()) confirmLeave = true else onClose()
    }
    BackHandler(onBack = requestClose)

    Column(Modifier.systemBarsPadding().fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = requestClose) { Text("Close") }
            Text(
                if (current != null) "${session.position + 1} of ${session.total}" else "Done",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { if (queued > 0) confirmFinish = true else onClose() },
            ) { Text(if (queued > 0) "Finish ($queued)" else "Finish") }
        }

        if (current != null) {
            Text(
                current.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 10.dp)
                    .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                    .pointerInput(current.id) {
                        detectDragGestures(
                            onDragEnd = {
                                if (abs(offsetX.value) > widthPx * SWIPE_FRACTION) {
                                    decide(if (offsetX.value < 0) Decision.TRASH else Decision.KEEP)
                                } else {
                                    scope.launch { offsetX.animateTo(0f, tween(150)) }
                                }
                            },
                            onDragCancel = { scope.launch { offsetX.animateTo(0f, tween(150)) } },
                        ) { change, drag ->
                            change.consume()
                            scope.launch { offsetX.snapTo(offsetX.value + drag.x) }
                        }
                    }
                    .graphicsLayer {
                        translationX = offsetX.value
                        rotationZ = offsetX.value / 40f
                    },
            ) {
                val shown = bitmap
                if (shown != null) {
                    Image(
                        bitmap = shown,
                        contentDescription = current.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                }
                val strength = (abs(offsetX.value) / (widthPx * SWIPE_FRACTION)).coerceIn(0f, 1f)
                Text(
                    "TRASH",
                    color = TrashRed,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .alpha(if (offsetX.value < 0) strength else 0f),
                )
                Text(
                    "KEEP",
                    color = KeepGreen,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(16.dp)
                        .alpha(if (offsetX.value > 0) strength else 0f),
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(onClick = { decide(Decision.TRASH) }, modifier = Modifier.weight(1f)) { Text("Trash") }
                TextButton(onClick = undo, enabled = session.canUndo) { Text("Undo") }
                Button(onClick = { decide(Decision.KEEP) }, modifier = Modifier.weight(1f)) { Text("Keep") }
            }
            Text(
                "Swipe left to trash, right to keep. Nothing is moved until Finish.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
            )
        } else {
            Column(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (queued > 0) "$queued marked for trash." else "You reviewed everything here.",
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(16.dp))
                if (queued > 0) {
                    Button(onClick = { confirmFinish = true }) { Text("Finish ($queued)") }
                    Spacer(Modifier.height(8.dp))
                }
                TextButton(onClick = undo, enabled = session.canUndo) { Text("Undo last") }
            }
        }
    }

    if (confirmFinish) {
        AlertDialog(
            onDismissRequest = { confirmFinish = false },
            title = { Text("Move $queued ${if (queued == 1) "photo" else "photos"} to trash?") },
            text = { Text("Android will ask you to confirm next. Trashed photos stay recoverable for 30 days.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmFinish = false
                    waiting = true
                }) { Text("Move to trash") }
            },
            dismissButton = { TextButton(onClick = { confirmFinish = false }) { Text("Cancel") } },
        )
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Leave the review?") },
            text = {
                Text("$queued marked for trash but nothing was moved yet. Leaving drops those marks; the photos stay on your phone.")
            },
            confirmButton = { TextButton(onClick = { confirmLeave = false; onClose() }) { Text("Leave") } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Stay") } },
        )
    }

    if (waiting) {
        LaunchedEffect(Unit) {
            val ids = session.trashQueue
            var state = if (TrashCoordinator.request(ids)) "pending" else "failed"
            while (state == "pending") {
                delay(500)
                state = TrashCoordinator.status()
            }
            val moved = state == "done"
            session.trashed(moved)
            tick++
            waiting = false
            Toast.makeText(
                context,
                if (moved) "Moved ${ids.size} to trash" else "Nothing was moved",
                Toast.LENGTH_SHORT,
            ).show()
        }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Confirm on your phone") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.height(28.dp).width(28.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.width(14.dp))
                    Text("Android is asking you to confirm moving the photos to the trash.")
                }
            },
            confirmButton = {},
        )
    }
}

private const val SWIPE_FRACTION = 0.28f
