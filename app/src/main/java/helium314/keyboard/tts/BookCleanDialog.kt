// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.app.TimePickerDialog
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import helium314.keyboard.latin.WritingTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Open Read (test 458, Jarrod): Clean Book & Overnight Cleanup Queue dialog.
 *
 * Lets the user:
 * - Run < 1 sec Instant OCR Scrub on any rough scanned book
 * - Run resumable chunk-by-chunk AI Deep Clean (Qwen 1.5B Quick or Qwen 4B Better) immediately
 * - Stack multiple books into an Overnight Queue and schedule a start time (10 PM, 11 PM, 12 AM, 1 AM, or custom)
 * - Pause/Resume anytime (progress saved after every single chunk) or Restore Original backup
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BookCleanDialog(
    targetBook: ReaderBook?,
    accent: Color,
    onDismiss: () -> Unit,
    onBookTextChanged: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val queueState by BookCleaner.state.collectAsState()

    val surfaceCard = Color(0xFF2B2D33)
    val elevatedCard = Color(0xFF353842)
    val dim = Color(0xFF9EA3AA)
    val green = Color(0xFF34D399)

    var selectedModelId by remember { mutableStateOf(WritingTools.QUICK.id) }
    var startFromCurrent by remember(targetBook?.id) { mutableStateOf((targetBook?.paragraphIndex ?: 0) > 0) }
    var scrubbing by remember { mutableStateOf(false) }
    var hasBackup by remember(targetBook?.id, queueState.revision) {
        mutableStateOf(targetBook != null && BookReaderStore.hasOriginalBackup(ctx, targetBook.id))
    }

    val quickReady = WritingTools.isReady(ctx, WritingTools.QUICK)
    val betterReady = WritingTools.isReady(ctx, WritingTools.BETTER)
    val chosenModel = if (selectedModelId == WritingTools.BETTER.id) WritingTools.BETTER else WritingTools.QUICK
    val chosenReady = if (selectedModelId == WritingTools.BETTER.id) betterReady else quickReady

    val pendingCount = queueState.items.count {
        it.status == BookCleaner.Status.QUEUED || it.status == BookCleaner.Status.PAUSED || it.status == BookCleaner.Status.CLEANING
    }

    fun pickScheduleTime(hour24: Int, minute: Int) {
        if (pendingCount == 0 && targetBook != null) {
            // Auto-add the currently open book to the overnight queue when setting a timer!
            if (!chosenReady) {
                Toast.makeText(ctx, "Download ${chosenModel.label} first to schedule AI cleanup", Toast.LENGTH_LONG).show()
                return
            }
            BookCleaner.enqueueBook(ctx, targetBook, selectedModelId, startFromCurrent, moveToFront = false)
        }
        val triggerMs = BookCleaner.nextTriggerMillis(hour24, minute)
        BookCleanScheduler.scheduleOvernight(ctx, triggerMs)
        Toast.makeText(ctx, "Scheduled overnight cleanup for ${BookCleaner.formatScheduleTime(triggerMs)}", Toast.LENGTH_LONG).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF23252A),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Text(
                text = if (targetBook != null) "✨ Clean Up Book" else "🌙 Overnight Cleanup Queue",
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // SECTION 1: Selected Book Cleanup Controls
                if (targetBook != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(surfaceCard)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            targetBook.title,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )

                        // Pass 1: Instant Rule-Based OCR Scrubber (< 1 sec)
                        OutlinedButton(
                            onClick = {
                                if (scrubbing) return@OutlinedButton
                                scrubbing = true
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) {
                                        BookCleaner.runInstantScrubOnBook(ctx, targetBook.id)
                                    }
                                    scrubbing = false
                                    hasBackup = BookReaderStore.hasOriginalBackup(ctx, targetBook.id)
                                    onBookTextChanged(targetBook.id)
                                    Toast.makeText(
                                        ctx,
                                        res?.summary() ?: "Couldn't scrub this book",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            },
                            enabled = !scrubbing,
                            modifier = Modifier.fillMaxWidth(),
                            border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(
                                if (scrubbing) "Scrubbing…" else "⚡ Instant Clean (< 1 sec · Headers & Broken Lines)",
                                color = accent,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

                        // Pass 2: AI Deep Clean Model Selector (Quick 1.5B vs Better 4B)
                        Text("AI Deep Clean Model (Fixes OCR Typos in Chunks)", fontSize = 12.sp, color = dim, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf(
                                Triple(WritingTools.QUICK.id, "✨ Quick 1.5B", quickReady),
                                Triple(WritingTools.BETTER.id, "🧠 Better 4B", betterReady),
                            ).forEach { (id, label, ready) ->
                                val sel = selectedModelId == id
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (sel) accent.copy(alpha = 0.22f) else elevatedCard)
                                        .border(1.dp, if (sel) accent else Color.Transparent, RoundedCornerShape(10.dp))
                                        .clickable { selectedModelId = id }
                                        .padding(horizontal = 8.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(if (ready) green else dim),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(label, fontSize = 12.sp, color = Color.White, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium)
                                }
                            }
                        }

                        if (!chosenReady) {
                            Button(
                                onClick = { WritingTools.startDownload(ctx, chosenModel) },
                                colors = ButtonDefaults.buttonColors(containerColor = accent),
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text("Download ${chosenModel.label} (${chosenModel.sizeText})", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Start from my current spot", fontSize = 13.sp, color = Color.White)
                                    Text("Cleans upcoming pages first so you can listen sooner", fontSize = 11.sp, color = dim)
                                }
                                Switch(
                                    checked = startFromCurrent,
                                    onCheckedChange = { startFromCurrent = it },
                                    colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = accent),
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Button(
                                    onClick = {
                                        BookCleaner.enqueueBook(ctx, targetBook, selectedModelId, startFromCurrent, moveToFront = true)
                                        BookCleanScheduler.startNow(ctx)
                                        Toast.makeText(ctx, "Cleaning ${targetBook.title} in background…", Toast.LENGTH_SHORT).show()
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(vertical = 10.dp),
                                ) {
                                    Text("▶ Clean Now", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                                OutlinedButton(
                                    onClick = {
                                        BookCleaner.enqueueBook(ctx, targetBook, selectedModelId, startFromCurrent, moveToFront = false)
                                        Toast.makeText(ctx, "Added \"${targetBook.title}\" to overnight queue", Toast.LENGTH_SHORT).show()
                                    },
                                    border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.7f)),
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(vertical = 10.dp),
                                ) {
                                    Text("🌙 Queue Overnight", fontSize = 12.5.sp, color = accent, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }

                        if (hasBackup) {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) {
                                            BookCleaner.removeFromQueue(ctx, targetBook.id)
                                            BookReaderStore.restoreOriginalBackup(ctx, targetBook.id)
                                        }
                                        if (ok) {
                                            hasBackup = false
                                            BookCleaner.updateRuntime(ctx, bumpRevision = true)
                                            onBookTextChanged(targetBook.id)
                                            Toast.makeText(ctx, "Restored original book text", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                modifier = Modifier.align(Alignment.End),
                            ) {
                                Text("↩ Restore Original Backup", color = Color(0xFFFFB74D), fontSize = 12.sp)
                            }
                        }
                    }
                }

                // SECTION 2: Overnight Schedule & Timer
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(surfaceCard)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("⏰ Overnight Timer", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Color.White)
                    Text(
                        "Pick a time to automatically start cleaning your queued books while you sleep. Progress saves after every chunk.",
                        fontSize = 11.5.sp,
                        color = dim,
                        lineHeight = 16.sp,
                    )

                    if (queueState.scheduledAtMillis > System.currentTimeMillis()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(accent.copy(alpha = 0.16f))
                                .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "⏰ ${BookCleaner.formatScheduleTime(queueState.scheduledAtMillis)}",
                                color = Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { BookCleanScheduler.cancelSchedule(ctx) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text("Clear", color = Color(0xFFFF6B6B), fontSize = 12.sp)
                            }
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            "10:00 PM" to (22 to 0),
                            "11:00 PM" to (23 to 0),
                            "12:00 AM" to (0 to 0),
                            "1:00 AM" to (1 to 0),
                        ).forEach { (label, hm) ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(elevatedCard)
                                    .clickable { pickScheduleTime(hm.first, hm.second) }
                                    .padding(horizontal = 11.dp, vertical = 6.dp),
                            ) {
                                Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(accent.copy(alpha = 0.22f))
                                .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(50))
                                .clickable {
                                    TimePickerDialog(
                                        ctx,
                                        { _, h, m -> pickScheduleTime(h, m) },
                                        22,
                                        0,
                                        false,
                                    ).show()
                                }
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                        ) {
                            Text("Custom…", color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Only run overnight while charging", fontSize = 12.5.sp, color = Color.White, modifier = Modifier.weight(1f))
                        Switch(
                            checked = queueState.onlyWhileCharging,
                            onCheckedChange = { BookCleaner.setOnlyWhileCharging(ctx, it) },
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = accent),
                        )
                    }
                }

                // SECTION 3: Active & Queued Books List
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(surfaceCard)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Cleanup Queue (${queueState.items.size})", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Color.White)
                        if (queueState.running) {
                            TextButton(
                                onClick = { BookCleanScheduler.pauseNow(ctx) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            ) {
                                Text("⏸ Pause", color = Color(0xFFFFB74D), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        } else if (pendingCount > 0) {
                            TextButton(
                                onClick = { BookCleanScheduler.startNow(ctx) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            ) {
                                Text("▶ Start Now", color = accent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    if (queueState.statusMessage.isNotBlank()) {
                        Text(queueState.statusMessage, fontSize = 11.5.sp, color = dim)
                    }

                    if (queueState.items.isEmpty()) {
                        Text(
                            "No books queued yet. Tap ⋮ on any book in your Library → \"✨ Clean up book\" to queue rough scanned books.",
                            fontSize = 12.sp,
                            color = dim,
                            lineHeight = 17.sp,
                        )
                    } else {
                        queueState.items.forEach { item ->
                            val isActive = queueState.running && queueState.activeBookId == item.bookId
                            val modelTag = if (item.modelId == WritingTools.BETTER.id) "4B" else "1.5B"
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(elevatedCard)
                                    .border(
                                        width = 1.dp,
                                        color = when {
                                            isActive -> accent
                                            item.status == BookCleaner.Status.DONE -> green.copy(alpha = 0.45f)
                                            else -> Color.Transparent
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                    )
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        item.bookTitle,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(modelTag, color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    if (!isActive) {
                                        Text(
                                            "✕",
                                            color = dim,
                                            fontSize = 13.sp,
                                            modifier = Modifier
                                                .clickable { BookCleaner.removeFromQueue(ctx, item.bookId) }
                                                .padding(start = 8.dp),
                                        )
                                    }
                                }
                                val statusColor = when (item.status) {
                                    BookCleaner.Status.DONE -> green
                                    BookCleaner.Status.ERROR -> Color(0xFFFF6B6B)
                                    BookCleaner.Status.CLEANING -> accent
                                    else -> dim
                                }
                                Text(
                                    item.statusNote.ifBlank { item.status.name.lowercase().replaceFirstChar { it.uppercaseChar() } },
                                    color = statusColor,
                                    fontSize = 11.5.sp,
                                )
                                if (item.totalChunks > 0 && item.status != BookCleaner.Status.DONE) {
                                    LinearProgressIndicator(
                                        progress = { item.fraction },
                                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                                        color = accent,
                                        trackColor = Color.White.copy(alpha = 0.12f),
                                    )
                                }
                            }
                        }
                        if (queueState.items.any { it.status == BookCleaner.Status.DONE }) {
                            TextButton(
                                onClick = { BookCleaner.clearCompleted(ctx) },
                                modifier = Modifier.align(Alignment.End),
                            ) {
                                Text("Clear completed", color = dim, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done", color = accent, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}
