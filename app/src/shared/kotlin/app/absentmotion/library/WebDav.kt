package app.absentmotion.library

import java.io.File
import java.io.IOException

internal object WebDav {
    fun upload(folder: String, user: String, password: String, file: File, name: String): String {
        throw IOException("Offline")
    }
}
