package io.github.pr0zak.avinoxsync

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The cleaned app log, to save as a file, copy or share. */
@Composable
fun ShareLogDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { text = AppLog.report(context) }
    ShareTextDialog("Share log", "This is the full log. Private details are removed.", text, "zevosync-log", mono = true, onClose = onClose)
}

/** Shows all of [text] first; it then goes to a file, the clipboard or the phone's share sheet. Null [text]: still loading. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShareTextDialog(
    title: String, note: String, text: String?, fileName: String, mono: Boolean = false,
    onClose: () -> Unit, above: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val c = Avx.c
    // What the last button press did, and whether it failed.
    var done by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var saving by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<Uri?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        target = uri
    }
    // After the phone was turned in the file picker, the text can be ready later than the file's place.
    LaunchedEffect(target, text == null) {
        val uri = target ?: return@LaunchedEffect
        if (text == null) return@LaunchedEffect
        saving = true
        done = if (AppLog.saveTo(context, uri, text)) "File saved." to false else "Could not save the file." to true
        saving = false
        target = null
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Column {
                above()
                Text(note, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                if (text == null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else SelectionContainer {
                    Text(
                        text, fontFamily = if (mono) FontFamily.Monospace else null, fontSize = if (mono) 11.sp else 12.sp,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).clip(RoundedCornerShape(10.dp))
                            .background(c.panel2).verticalScroll(rememberScrollState()).padding(10.dp),
                    )
                }
                done?.let { (what, failed) ->
                    Text(what, fontSize = 13.sp, color = if (failed) c.warn else c.accent, modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = {
            FlowRow(horizontalArrangement = Arrangement.End) {
                TextButton(enabled = text != null && !saving, onClick = {
                    // A phone can be without a file picker.
                    if (runCatching { save.launch(AppLog.fileName(fileName)) }.isFailure) done = "Could not open the file picker." to true
                }) { Text("Save file") }
                TextButton(enabled = text != null, onClick = {
                    val clip = AppLog.forClipboard(text.orEmpty())
                    done = runCatching { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(title, clip)) }
                        .fold({ (if (clip == text) "Text copied." else "The log is long: only the newest part was copied.") to false }, { "Could not copy the text." to true })
                }) { Text("Copy text") }
                TextButton(enabled = text != null, onClick = {
                    if (!AppLog.share(context, title, fileName, text.orEmpty())) done = "Could not open the share menu." to true
                }) { Text("Share") }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}
