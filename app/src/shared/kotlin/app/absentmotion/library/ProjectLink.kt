package app.absentmotion.library

import app.absentmotion.R
import app.absentmotion.i18n.txt
import app.absentmotion.ui.home.TrustedHttp
import app.absentmotion.ui.home.UpdateSource
import java.io.File
import java.io.IOException
import java.net.URI

internal class ProjectLinkImportFailure(val detail: String) : IOException(detail)

internal const val AlightStorageHost = ""

internal fun isAlightShare(link: URI): Boolean = false

internal fun projectFileLink(text: String): URI? = null

internal fun projectFileHttp(link: URI) = linkHttp { false }

internal fun projectFileHop(link: URI, url: URI): Boolean = false

internal fun linkHttp(quiet: Boolean = false, timeout: Int = 10_000, allows: (URI) -> Boolean) = TrustedHttp(object : UpdateSource {
    override val releases = ""
    override fun asset(tag: String, name: String) = ""
    override fun allows(url: URI, first: Boolean) = false
}, connectMs = timeout, readMs = timeout, quiet = quiet)

internal fun standardHttps(url: URI) = false

internal fun alightPage(url: URI): Boolean = false

internal fun alightPackageUrl(share: URI): URI? = null

internal fun alightHttps(link: URI): URI = link

internal fun externalAlightLink(text: String): URI? = null

internal fun resolveAlightPage(link: URI, http: TrustedHttp): URI = throw ImportFailed(txt(R.string.project_link_alight))

internal suspend fun <T> withProjectLinkFile(link: URI, cache: File, http: TrustedHttp, use: suspend (File) -> T): T {
    throw ImportFailed(txt(R.string.project_link_alight))
}
