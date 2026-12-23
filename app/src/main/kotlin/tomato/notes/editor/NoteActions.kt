package tomato.notes.editor

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.graphics.drawable.LayerDrawable
import android.os.PersistableBundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.simplemobiletools.commons.extensions.applyColorFilter
import com.simplemobiletools.commons.extensions.baseConfig
import com.simplemobiletools.commons.extensions.convertToBitmap
import com.simplemobiletools.commons.extensions.showErrorToast
import com.simplemobiletools.commons.extensions.toast
import com.simplemobiletools.commons.helpers.isNougatPlus
import com.simplemobiletools.commons.helpers.isTiramisuPlus
import tomato.notes.R
import tomato.notes.activities.SplashActivity
import tomato.notes.helpers.OPEN_NOTE_ID
import tomato.notes.models.Note

// What the note menu does with the open note without changing it. The text is passed in, as the screen
// may be ahead of the saved note.

@SuppressLint("NewApi")
fun Activity.copyNoteToClipboard(note: Note, text: String?) {
    if (text.isNullOrEmpty()) {
        toast(R.string.nothing_to_copy)
        return
    }

    try {
        val clip = ClipData.newPlainText(getString(R.string.app_launcher_name), text)
        if (note.isLocked() && isNougatPlus()) {
            // ClipDescription.EXTRA_IS_SENSITIVE: Android 13+ hides the text in its clipboard preview
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        // Android 13+ shows its own confirmation
        if (!isTiramisuPlus()) {
            toast(R.string.note_copied)
        }
    } catch (e: Exception) {
        // a very long note can be over the size limit of the clipboard
        showErrorToast(e)
    }
}

fun Activity.shareNote(note: Note, text: String) {
    if (text.isEmpty()) {
        toast(R.string.cannot_share_empty_text)
        return
    }

    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        putExtra(Intent.EXTRA_SUBJECT, note.title)
        putExtra(Intent.EXTRA_TEXT, text)
        type = "text/plain"
    }
    startActivity(Intent.createChooser(shareIntent, getString(com.simplemobiletools.commons.R.string.share_via)))
}

fun Activity.printNote(note: Note, text: String) {
    try {
        val webView = WebView(this)
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = false

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) {
                    toast(com.simplemobiletools.commons.R.string.unknown_error_occurred)
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                createPrintJob(view, note.title)
            }
        }

        webView.loadData(text.replace("#", "%23"), "text/plain", "UTF-8")
    } catch (e: Exception) {
        showErrorToast(e)
    }
}

private fun Activity.createPrintJob(webView: WebView, jobName: String) {
    val printAdapter = webView.createPrintDocumentAdapter(jobName)
    val printManager = getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
    try {
        printManager.print(jobName, printAdapter, PrintAttributes.Builder().build())
    } catch (e: IllegalStateException) {
        showErrorToast(e)
    }
}

@SuppressLint("NewApi")
fun Activity.createNoteShortcut(note: Note) {
    val manager = getSystemService(ShortcutManager::class.java)
    if (!manager.isRequestPinShortcutSupported) {
        return
    }

    val drawable = resources.getDrawable(R.drawable.shortcut_note).mutate()
    (drawable as LayerDrawable).findDrawableByLayerId(R.id.shortcut_plus_background).applyColorFilter(baseConfig.appIconColor)

    val intent = Intent(this, SplashActivity::class.java)
    intent.action = Intent.ACTION_VIEW
    intent.putExtra(OPEN_NOTE_ID, note.id)
    intent.flags = intent.flags or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY

    val shortcut = ShortcutInfo.Builder(this, note.hashCode().toString())
        .setShortLabel(note.title)
        .setIcon(Icon.createWithBitmap(drawable.convertToBitmap()))
        .setIntent(intent)
        .build()

    manager.requestPinShortcut(shortcut, null)
}
