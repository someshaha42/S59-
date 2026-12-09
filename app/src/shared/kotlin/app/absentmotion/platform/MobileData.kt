package app.absentmotion.platform

import android.content.Context
import app.absentmotion.globalState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.R
import app.absentmotion.i18n.AppText
import java.io.IOException
import java.util.concurrent.CountDownLatch

class MobileDataRefused : IOException(AppText.get(R.string.mobile_data_refused))

object MobileData {
    const val KEY = "askMobileData"

    class Question {
        internal val answered = CountDownLatch(1)
        @Volatile internal var yes = false
        internal var waiters = 0
    }

    var question by globalState { mutableStateOf<Question?>(null) }
        private set

    fun install(context: Context) {}

    fun check(quiet: Boolean = false) {}

    fun answer(yes: Boolean) {
        question = null
    }
}
