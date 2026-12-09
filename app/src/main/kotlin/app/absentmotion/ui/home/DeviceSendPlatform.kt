package app.absentmotion.ui.home

import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import app.absentmotion.R
import app.absentmotion.platform.Context

internal fun sendDeviceName(context: Context): String = Build.MODEL

internal fun sendWifiName(context: Context): String? = null

internal fun wifiSettings(context: Context): (() -> Unit)? = null

internal fun sendHelp(): Pair<Int, Int?> = R.string.send_help_linux to null

internal fun holdFastWifi(context: Context): () -> Unit = {}

internal fun openSendSettings() {}

@Composable
internal fun SendPermitted(onClose: () -> Unit, content: @Composable () -> Unit) {
    LaunchedEffect(Unit) { onClose() }
}

@Composable
internal fun SendScanner(modifier: Modifier, onClose: () -> Unit, onText: (String) -> Unit) {
    LaunchedEffect(Unit) { onClose() }
}
