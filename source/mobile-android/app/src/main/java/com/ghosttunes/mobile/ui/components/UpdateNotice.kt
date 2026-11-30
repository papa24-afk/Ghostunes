package com.ghosttunes.mobile.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.ghosttunes.mobile.data.update.UpdateChecker
import com.ghosttunes.mobile.ui.theme.GT

/** On app start (at most once a day): "A new version of Ghosttunes is out" with a Download button. */
@Composable
fun UpdateNotice() {
    val context = LocalContext.current
    var update by remember { mutableStateOf<UpdateChecker.Update?>(null) }
    LaunchedEffect(Unit) { update = UpdateChecker.check(context) }
    update?.let { u -> UpdateDialog(u, onDismiss = { UpdateChecker.snooze(context); update = null }) }
}

@Composable
fun UpdateDialog(u: UpdateChecker.Update, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = GT.Surface1,
        title = { Text("Ghosttunes ${u.versionName} is out", color = GT.Text) },
        text = {
            Text(
                (u.notes.takeIf { it.isNotBlank() }?.let { "$it\n\n" } ?: "") +
                    "Download it and open the file to update (your music and settings stay).",
                color = GT.TextSecondary,
            )
        },
        confirmButton = {
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u.downloadUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                onDismiss()
            }) { Text("Download", color = GT.Accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Later", color = GT.TextSecondary) } },
    )
}
