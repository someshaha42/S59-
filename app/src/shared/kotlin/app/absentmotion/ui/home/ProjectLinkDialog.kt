package app.absentmotion.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import app.absentmotion.platform.Uri

@Composable
internal fun ProjectLinkDialog(onDismiss: () -> Unit, initialValue: String = "", onImport: suspend (Uri, Boolean) -> Unit) {
    LaunchedEffect(Unit) { onDismiss() }
}

@Composable
internal fun ProjectQrPictureButton(label: Int, enabled: Boolean, onClick: () -> Unit) {
    DialogPill(stringResource(label), primary = false, enabled = enabled, onClick = onClick)
}
