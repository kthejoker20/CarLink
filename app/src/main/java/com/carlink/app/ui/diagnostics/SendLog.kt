package com.carlink.app.ui.diagnostics

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.carlink.app.R
import com.carlink.app.diagnostics.LogUpload
import com.carlink.app.ui.components.CarSheet
import com.carlink.app.ui.premium.GlassButton
import com.carlink.app.ui.settings.isCar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where "Send log" is: no sheet, sending, or the outcome (null [result] while it is sent). */
internal sealed interface SendLogStage {
    data object Closed : SendLogStage
    data class Open(val result: LogUpload.Result?) : SendLogStage
}

/**
 * Personal build: Diagnostics' "Send log" ([LogUpload]). Returns the action that starts it and
 * shows a sheet that says "Sending" until it says the log is on GitHub, or why it is not.
 * Closing the sheet does not stop the upload.
 */
@Composable
fun rememberSendLog(): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf<SendLogStage>(SendLogStage.Closed) }
    var sending by remember { mutableStateOf(false) }
    (stage as? SendLogStage.Open)?.let { SendLogSheet(it.result) { stage = SendLogStage.Closed } }
    return remember {
        {
            stage = SendLogStage.Open(null)
            if (!sending) {
                sending = true
                val header = logHeader(context)
                scope.launch {
                    val result = withContext(Dispatchers.IO) { LogUpload.send(context.applicationContext, header) }
                    sending = false
                    stage = SendLogStage.Open(result)
                }
            }
        }
    }
}

@Composable
internal fun SendLogSheet(result: LogUpload.Result?, onDone: () -> Unit) {
    val title = stringResource(when (result) {
        null -> R.string.carlink_diag_log_send_sending
        is LogUpload.Result.Sent -> R.string.carlink_diag_log_send_sent
        else -> R.string.carlink_diag_log_send_failed
    })
    val body = when (result) {
        null -> stringResource(R.string.carlink_diag_log_send_sending_body)
        is LogUpload.Result.Sent -> stringResource(R.string.carlink_diag_log_send_sent_body, maxOf(1, result.bytes / 1000), result.name)
        is LogUpload.Result.Refused -> stringResource(when (result.code) {
            401 -> R.string.carlink_diag_log_send_bad_token
            403, 404 -> R.string.carlink_diag_log_send_no_access
            else -> R.string.carlink_diag_log_send_refused
        }, result.code)
        LogUpload.Result.NoInternet -> stringResource(R.string.carlink_diag_log_send_no_internet)
        LogUpload.Result.ConnectionFailed -> stringResource(R.string.carlink_diag_log_send_connection)
        LogUpload.Result.NothingToSend -> stringResource(R.string.carlink_diag_log_send_nothing)
    }
    CarSheet(title, onDismiss = onDone) {
        Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(if (isCar) 20.dp else 14.dp))
        GlassButton(stringResource(R.string.carlink_report_done), onDone, icon = R.drawable.carlink_ic_check)
    }
}
