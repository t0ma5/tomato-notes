package tomato.notes.dialogs

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.DialogInterface
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import com.simplemobiletools.commons.activities.BaseSimpleActivity
import com.simplemobiletools.commons.dialogs.ConfirmationDialog
import com.simplemobiletools.commons.extensions.*
import com.simplemobiletools.commons.helpers.PROTECTION_FINGERPRINT
import tomato.notes.R
import tomato.notes.databinding.DialogUnlockNotesBinding
import tomato.notes.databinding.ItemLockedNoteBinding
import tomato.notes.models.Note

class UnlockNotesDialog(val activity: BaseSimpleActivity, val notes: List<Note>, callback: (unlockedNotes: List<Note>) -> Unit) {
    private var dialog: AlertDialog? = null
    private val binding = DialogUnlockNotesBinding.inflate(activity.layoutInflater)
    private val view = binding.root
    private val redColor = activity.getColor(com.simplemobiletools.commons.R.color.md_red)
    // md_green_700: md_green is only 2.8:1 on light backgrounds
    private val greenColor = activity.getColor(com.simplemobiletools.commons.R.color.md_green_700)
    private val unlockedNoteIds = mutableListOf<Long>()

    init {
        for (note in notes) {
            addLockedNoteView(note)
        }

        activity.getAlertDialogBuilder()
            .setPositiveButton(com.simplemobiletools.commons.R.string.skip, null)
            .setNegativeButton(com.simplemobiletools.commons.R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(view, this, R.string.unlock_notes, cancelOnTouchOutside = false) { alertDialog ->
                    dialog = alertDialog
                    alertDialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                        callback(unlockedNoteIds.mapNotNull { id -> notes.firstOrNull { it.id == id } })
                        alertDialog.dismiss()
                    }
                }
            }
    }

    private fun addLockedNoteView(note: Note) {
        ItemLockedNoteBinding.inflate(activity.layoutInflater).apply {
            binding.notesHolder.addView(this.root)
            activity.updateTextColors(binding.notesHolder)
            lockedNoteTitle.text = note.title
            lockedUnlockedImage.applyColorFilter(redColor)
            lockedNoteHolder.setOnClickListener {
                if (note.id !in unlockedNoteIds) {
                    activity.performNoteSecurityCheck(note) {
                        unlockedNoteIds.add(note.id!!)
                        lockedUnlockedImage.apply {
                            setImageResource(R.drawable.ic_lock_open_vector)
                            applyColorFilter(greenColor)
                            contentDescription = activity.getString(R.string.a11y_note_unlocked)
                        }
                        updatePositiveButton()
                    }
                } else {
                    unlockedNoteIds.remove(note.id)
                    lockedUnlockedImage.apply {
                        setImageResource(com.simplemobiletools.commons.R.drawable.ic_lock_vector)
                        applyColorFilter(redColor)
                        contentDescription = activity.getString(R.string.a11y_note_locked)
                    }
                    updatePositiveButton()
                }
            }
        }
    }

    private fun updatePositiveButton() {
        dialog?.getButton(DialogInterface.BUTTON_POSITIVE)?.text = if (unlockedNoteIds.isNotEmpty()) {
            activity.getString(com.simplemobiletools.commons.R.string.ok)
        } else {
            activity.getString(com.simplemobiletools.commons.R.string.skip)
        }
    }
}

// Asks for a note's lock. A fingerprint lock is never removed when no fingerprint can be read (none enrolled, the sensor
// is unavailable, a security update is pending): the note stays locked and the device's screen lock is offered instead.
fun Activity.performNoteSecurityCheck(note: Note, failureCallback: (() -> Unit)? = null, successCallback: () -> Unit) {
    if (note.protectionType == PROTECTION_FINGERPRINT && !isBiometricIdAvailable()) {
        ConfirmationDialog(
            this,
            "",
            R.string.fingerprint_lock_unavailable,
            R.string.use_screen_lock,
            com.simplemobiletools.commons.R.string.cancel
        ) {
            showScreenLockPrompt(successCallback, failureCallback)
        }
    } else {
        performSecurityCheck(
            protectionType = note.protectionType,
            requiredHash = note.protectionHash,
            successCallback = { _, _ -> successCallback() },
            failureCallback = failureCallback
        )
    }
}

// The system prompt for the device PIN, pattern or password (or a biometric, should one be usable again).
// androidx.biometric shows the system's confirm-credential screen itself on Android versions without a combined prompt.
private fun Activity.showScreenLockPrompt(successCallback: () -> Unit, failureCallback: (() -> Unit)?) {
    val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    if (this !is FragmentActivity || keyguardManager?.isDeviceSecure != true) {
        toast(R.string.screen_lock_not_set, Toast.LENGTH_LONG)
        failureCallback?.invoke()
        return
    }

    val promptInfo = BiometricPrompt.PromptInfo.Builder()
        .setTitle(getText(com.simplemobiletools.commons.R.string.authenticate))
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        .build()

    val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            successCallback()
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            val isCanceledByUser = errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON || errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                errorCode == BiometricPrompt.ERROR_CANCELED
            if (!isCanceledByUser) {
                toast(errString.toString())
            }
            failureCallback?.invoke()
        }
    }

    try {
        BiometricPrompt(this, callback).authenticate(promptInfo)
    } catch (e: Exception) {
        showErrorToast(e)
        failureCallback?.invoke()
    }
}
