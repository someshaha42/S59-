package app.absentmotion.library

import app.absentmotion.ui.home.TrustedHttp
import java.net.URI

internal data class AlightLinkPreview(val title: String, val description: String?, val thumbnail: ByteArray?)

internal fun alightPreviewHttp() = linkHttp(quiet = true, timeout = 5_000) { false }

internal fun alightLinkPreview(link: URI, http: TrustedHttp): AlightLinkPreview? = null

internal fun alightPreviewFields(html: String): Map<String, String> = emptyMap()

internal fun alightThumbnail(page: URI, image: URI): Boolean = false
