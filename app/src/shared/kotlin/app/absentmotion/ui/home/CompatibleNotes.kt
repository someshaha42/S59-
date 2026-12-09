package app.absentmotion.ui.home

import androidx.compose.runtime.Composable

internal const val LowMemoryBytes = 2_500_000_000L

internal fun lowMemory(totalBytes: Long): Boolean = false

@Composable
internal fun LowMemoryNotice() {}

@Composable
internal fun compatibleNote(): String? = null
