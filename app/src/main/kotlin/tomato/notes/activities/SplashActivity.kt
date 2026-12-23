package tomato.notes.activities

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ShortcutManager
import com.simplemobiletools.commons.activities.BaseSplashActivity
import com.simplemobiletools.commons.helpers.isNougatMR1Plus
import com.simplemobiletools.commons.helpers.logIgnored
import tomato.notes.helpers.OPEN_NOTE_ID
import tomato.notes.helpers.SHORTCUT_NEW_CHECKLIST
import tomato.notes.helpers.SHORTCUT_NEW_TEXT_NOTE

class SplashActivity : BaseSplashActivity() {
    override fun initActivity() {
        removeLegacyDynamicShortcuts()

        // widgets send 0 when their note was deleted, open the app normally then
        val noteId = intent.getLongExtra(OPEN_NOTE_ID, -1L)
        if (noteId > 0L) {
            Intent(this, MainActivity::class.java).apply {
                putExtra(OPEN_NOTE_ID, noteId)
                startActivity(this)
            }
        } else {
            startActivity(Intent(this, NotesListActivity::class.java))
        }
        finish()
    }

    // New note / New checklist are static shortcuts now (res/xml/shortcuts.xml), older versions published them
    // as dynamic ones, which would show up twice. Pinned copies keep working, removing only unlists them.
    @SuppressLint("NewApi")
    private fun removeLegacyDynamicShortcuts() {
        if (isNougatMR1Plus()) {
            try {
                getSystemService(ShortcutManager::class.java)?.removeDynamicShortcuts(listOf(SHORTCUT_NEW_TEXT_NOTE, SHORTCUT_NEW_CHECKLIST))
            } catch (ignored: Exception) {
                logIgnored(ignored)
            }
        }
    }
}
