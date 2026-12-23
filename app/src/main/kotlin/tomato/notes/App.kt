package tomato.notes

import android.app.Application
import com.simplemobiletools.commons.extensions.checkUseEnglish
import com.simplemobiletools.commons.helpers.logIgnoredErrors
import tomato.notes.extensions.config

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        logIgnoredErrors = BuildConfig.DEBUG
        checkUseEnglish()
        config.applyDefaultDarkRedThemeIfNeeded()
        config.applyDefaultWidgetColorsIfNeeded()
    }
}
