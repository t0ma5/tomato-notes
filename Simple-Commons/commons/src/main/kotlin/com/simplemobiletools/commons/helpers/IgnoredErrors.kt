package com.simplemobiletools.commons.helpers

import android.util.Log

// Set by the app in debug builds: errors that are skipped on purpose then show up in logcat
var logIgnoredErrors = false

fun logIgnored(error: Throwable) {
    if (logIgnoredErrors) {
        Log.w("IgnoredError", error)
    }
}
