// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.preferences

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.Locale

/**
 * Open Keyboard (R9-2): live backup/restore progress state.
 *
 * Saving or restoring a large backup used to show only a brief toast, so users switched away
 * from Settings thinking nothing had happened. [BackupProgressTracker] holds an observable
 * state that the Settings UI renders as a non-dismissible progress dialog, updated from the
 * background executor without ever blocking the main thread.
 */

internal enum class BackupProgressMode { BACKUP, RESTORE }

internal enum class BackupProgressPhase { PREPARING, PACKING, ENCRYPTING, DECRYPTING, RESTORING, FINALIZING }

internal data class BackupProgressState(
    val active: Boolean = false,
    val mode: BackupProgressMode = BackupProgressMode.BACKUP,
    val phase: BackupProgressPhase = BackupProgressPhase.PREPARING,
    val filesDone: Int = 0,
    val filesTotal: Int = 0,
    val bytesDone: Long = 0L,
)

/** Formats [bytes] as a short human-readable string: "512 B", "7 KB", "123 MB" or "1.2 GB". */
internal fun formatBackupBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024
    if (kb < 1024) return "$kb KB"
    val mb = bytes / (1024 * 1024)
    if (mb < 1024) return "$mb MB"
    return "%.1f GB".format(Locale.US, mb / 1024.0)
}

/** Pure helper: human-readable status line for the current [state]. */
internal fun formatBackupProgressStatus(state: BackupProgressState): String = when (state.phase) {
    BackupProgressPhase.PREPARING ->
        if (state.mode == BackupProgressMode.BACKUP) "Preparing backup…" else "Preparing restore…"
    BackupProgressPhase.PACKING ->
        if (state.filesTotal > 0)
            "Packing files: ${state.filesDone} / ${state.filesTotal} (${formatBackupBytes(state.bytesDone)})"
        else "Packing settings…"
    BackupProgressPhase.ENCRYPTING -> "Encrypting backup…"
    BackupProgressPhase.DECRYPTING -> "Decrypting backup…"
    BackupProgressPhase.RESTORING ->
        if (state.filesDone > 0)
            "Restoring files: ${state.filesDone} files (${formatBackupBytes(state.bytesDone)})"
        else "Restoring settings…"
    BackupProgressPhase.FINALIZING -> "Finishing up…"
}

/** Intermediate updates are throttled to at most one per this many milliseconds. */
private const val PROGRESS_THROTTLE_MS = 200L

/**
 * Observable holder for the current backup/restore progress. State mutations are posted to the
 * main looper when [update]/[finish] are called from a background thread (applied immediately
 * when already on the main looper), so Compose recomposes safely and Robolectric tests can pump
 * the looper and observe transitions synchronously.
 */
internal object BackupProgressTracker {
    private val _state = mutableStateOf(BackupProgressState())

    /** Compose-observable state; read via `by BackupProgressTracker.state` in composables. */
    val state: State<BackupProgressState> get() = _state

    /** Convenience snapshot of the current state. */
    val current: BackupProgressState get() = _state.value

    /** Test hook: invoked on every emitted state so tests can record the full transition sequence. */
    internal var onStateChangedForTests: ((BackupProgressState) -> Unit)? = null

    @Volatile
    private var lastUpdateMs = 0L

    @Volatile
    private var lastPhase = BackupProgressPhase.PREPARING

    private fun onMainLooper(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    private fun emit(mutate: () -> Unit) {
        if (onMainLooper()) mutate()
        else Handler(Looper.getMainLooper()).post { mutate() }
    }

    private fun publish() {
        onStateChangedForTests?.invoke(_state.value)
    }

    /** Begins a tracked run: activates the state, resets counters and the throttle timestamp. */
    internal fun start(mode: BackupProgressMode, phase: BackupProgressPhase) {
        lastUpdateMs = 0L
        lastPhase = phase
        emit {
            _state.value = BackupProgressState(active = true, mode = mode, phase = phase)
            publish()
        }
    }

    /**
     * Updates the current phase and counters. Intermediate updates are throttled unless forced,
     * the phase changed, or the work completed ([filesDone] == [filesTotal] > 0).
     */
    internal fun update(
        phase: BackupProgressPhase,
        filesDone: Int = 0,
        filesTotal: Int = 0,
        bytesDone: Long = 0L,
        force: Boolean = false,
    ) {
        val now = SystemClock.uptimeMillis()
        val phaseChanged = phase != lastPhase
        val completed = filesTotal > 0 && filesDone == filesTotal
        if (!force && !phaseChanged && !completed && now - lastUpdateMs < PROGRESS_THROTTLE_MS) return
        lastUpdateMs = now
        lastPhase = phase
        emit {
            _state.value = _state.value.copy(
                phase = phase,
                filesDone = filesDone,
                filesTotal = filesTotal,
                bytesDone = bytesDone,
            )
            publish()
        }
    }

    /** Resets to an inactive state; safe to call from any thread. */
    internal fun finish() {
        lastUpdateMs = 0L
        lastPhase = BackupProgressPhase.PREPARING
        emit {
            _state.value = BackupProgressState()
            publish()
        }
    }
}

/**
 * Non-dismissible progress dialog shown while a backup or restore is running. The caller decides
 * visibility (`if (progressState.active) BackupProgressDialog(progressState)`); back-press and
 * outside-taps cannot dismiss it, and there is deliberately no cancel button (cancelling
 * mid-restore risks partial state).
 */
@Composable
internal fun BackupProgressDialog(state: BackupProgressState) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(if (state.mode == BackupProgressMode.BACKUP) "Saving backup…" else "Restoring backup…") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.phase == BackupProgressPhase.PACKING && state.filesTotal > 0) {
                    LinearProgressIndicator(
                        progress = { (state.filesDone.toFloat() / state.filesTotal.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Text(formatBackupProgressStatus(state))
                Text("Please keep this screen open until finished.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {},
    )
}