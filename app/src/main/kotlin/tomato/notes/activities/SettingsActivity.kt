package tomato.notes.activities

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Menu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.text.TextUtilsCompat
import androidx.core.view.ViewCompat
import com.simplemobiletools.commons.dialogs.ConfirmationDialog
import com.simplemobiletools.commons.dialogs.RadioGroupDialog
import com.simplemobiletools.commons.extensions.*
import com.simplemobiletools.commons.helpers.*
import com.simplemobiletools.commons.models.RadioItem
import tomato.notes.R
import tomato.notes.databinding.ActivitySettingsBinding
import tomato.notes.dialogs.BackupPasswordDialog
import tomato.notes.dialogs.ExportNotesDialog
import tomato.notes.dialogs.ManageAutoBackupsDialog
import tomato.notes.extensions.*
import tomato.notes.helpers.*
import tomato.notes.models.Note
import tomato.notes.models.Notebook
import tomato.notes.models.Widget
import tomato.notes.models.BackupData
import tomato.notes.models.BackupSettings
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.joda.time.LocalDate
import java.io.ByteArrayOutputStream
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import kotlin.system.exitProcess

class SettingsActivity : SimpleActivity() {
    private val notesFileType = "application/json"
    private val binding by viewBinding(ActivitySettingsBinding::inflate)
    private var isBackupRunning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        isMaterialActivity = true
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        updateMaterialActivityViews(binding.settingsCoordinator, binding.settingsHolder, useTransparentNavigation = true, useTopSearchMenu = false)
        setupMaterialScrollListener(binding.settingsNestedScrollview, binding.settingsToolbar)
    }

    override fun onResume() {
        super.onResume()
        setupPrimaryToolbar(binding.settingsToolbar, NavigationIcon.Arrow)

        setupCustomizeColors()
        setupUseEnglish()
        setupLanguage()
        setupAutosaveNotes()
        setupDisplaySuccess()
        setupClickableLinks()
        setupMonospacedFont()
        setupShowKeyboard()
        setupShowNotePicker()
        setupShowWordCount()
        setupEnableLineWrap()
        setupFontSize()
        setupNotebookColumns()
        setupGravity()
        setupCursorPlacement()
        setupIncognitoMode()
        setupCustomizeWidgetColors()
        setupNotesExport()
        setupNotesImport()
        setupEnableAutomaticBackups()
        setupBackupNow()
        setupManageAutomaticBackups()
        setupUseRecycleBin()
        setupEmptyRecycleBin()
        updateTextColors(binding.settingsNestedScrollview)
        // After updateTextColors, which would paint over the missed-backup warning color.
        // A scheduled backup may also have run while the screen was in the background
        updateAutomaticBackupsStatus()

        arrayOf(
            binding.settingsColorCustomizationSectionLabel,
            binding.settingsGeneralSettingsLabel,
            binding.settingsTextLabel,
            binding.settingsStartupLabel,
            binding.settingsSavingLabel,
            binding.settingsMigratingLabel,
            binding.settingsRecycleBinLabel,
            binding.settingsBackupsLabel,
        ).forEach {
            it.setTextColor(getPrimaryTextColor())
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        updateMenuItemColors(menu)
        return super.onCreateOptionsMenu(menu)
    }

    private val getContent = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            toast(com.simplemobiletools.commons.R.string.importing)
            importNotes(uri)
        }
    }

    private val saveDocument = registerForActivityResult(ActivityResultContracts.CreateDocument(notesFileType)) { uri ->
        if (uri != null) {
            toast(com.simplemobiletools.commons.R.string.exporting)
            NotesHelper(this).getNotes { allNotes ->
                // Locked notebooks first, then the per-note locks of what is left
                unlockNotebooksForExport(allNotes) { notes ->
                    val skippedNotes = allNotes.size - notes.size
                    requestUnlockNotes(notes) { unlockedNotes ->
                        val notLockedNotes = notes.filterNot { it.isLocked() }
                        val notesToExport = unlockedNotes + notLockedNotes
                        exportNotes(notesToExport, uri, pendingExportPassword, skippedNotes)
                        pendingExportPassword = null
                    }
                }
            }
        } else {
            pendingExportPassword = null
        }
    }

    private var pendingExportPassword: String? = null

    // Asks for the lock of every locked notebook that has notes, even when it was already unlocked in this session.
    // The callback gets the notes without those of notebooks the user did not unlock.
    private fun unlockNotebooksForExport(notes: List<Note>, callback: (allowedNotes: List<Note>) -> Unit) {
        ensureBackgroundThread {
            val usedNotebookIds = notes.map { it.notebookId }.toSet()
            // A note restored from the recycle bin can sit in a notebook that is still in the bin
            val lockedNotebooks = (notebooksDB.getNotebooks() + notebooksDB.getDeletedNotebooks())
                .filter { notebook ->
                    val notebookId = notebook.id
                    notebook.isLocked() && notebookId != null && notebookId in usedNotebookIds
                }
            runOnUiThread {
                val deniedNotebookIds = HashSet<Long>()
                unlockNextNotebookForExport(lockedNotebooks, 0, deniedNotebookIds) {
                    callback(notes.filterNot { it.notebookId in deniedNotebookIds })
                }
            }
        }
    }

    private fun unlockNextNotebookForExport(notebooks: List<Notebook>, index: Int, deniedNotebookIds: MutableSet<Long>, onDone: () -> Unit) {
        if (isDestroyed || isFinishing) {
            return
        }

        val notebook = notebooks.getOrNull(index)
        if (notebook == null) {
            onDone()
            return
        }

        // Only the first answer of a prompt counts
        var isAnswered = false
        val next: (Boolean) -> Unit = { isUnlocked ->
            if (!isAnswered) {
                isAnswered = true
                if (!isUnlocked) {
                    notebook.id?.let { deniedNotebookIds.add(it) }
                }
                unlockNextNotebookForExport(notebooks, index + 1, deniedNotebookIds, onDone)
            }
        }

        toast(getString(R.string.unlock_notebook_to_export, notebook.title))
        unlockNotebookIfNeeded(notebook, force = true, onCancel = { next(false) }) {
            next(true)
        }
    }

    private fun setupCustomizeColors() {
        // Material You follows the wallpaper only on Android 12+, so only hint at it there
        binding.settingsColorCustomizationHint.beVisibleIf(isSPlus())
        binding.settingsColorCustomizationHolder.setOnClickListener {
            openColorCustomization()
        }
    }

    private fun setupUseEnglish() {
        binding.settingsUseEnglishHolder.beVisibleIf((config.wasUseEnglishToggled || Locale.getDefault().language != "en") && !isTiramisuPlus())
        binding.settingsUseEnglish.isChecked = config.useEnglish
        binding.settingsUseEnglishHolder.setOnClickListener {
            binding.settingsUseEnglish.toggle()
            config.useEnglish = binding.settingsUseEnglish.isChecked
            exitProcess(0)
        }
    }

    private fun setupLanguage() {
        binding.settingsLanguage.text = Locale.getDefault().displayLanguage
        binding.settingsLanguageHolder.beVisibleIf(isTiramisuPlus())
        binding.settingsLanguageHolder.setOnClickListener {
            launchChangeAppLanguageIntent()
        }
    }

    private fun setupAutosaveNotes() {
        binding.settingsAutosaveNotes.isChecked = config.autosaveNotes
        binding.settingsAutosaveNotesHolder.setOnClickListener {
            binding.settingsAutosaveNotes.toggle()
            config.autosaveNotes = binding.settingsAutosaveNotes.isChecked
        }
    }

    private fun setupDisplaySuccess() {
        binding.settingsDisplaySuccess.isChecked = config.displaySuccess
        binding.settingsDisplaySuccessHolder.setOnClickListener {
            binding.settingsDisplaySuccess.toggle()
            config.displaySuccess = binding.settingsDisplaySuccess.isChecked
        }
    }

    private fun setupClickableLinks() {
        binding.settingsClickableLinks.isChecked = config.clickableLinks
        binding.settingsClickableLinksHolder.setOnClickListener {
            binding.settingsClickableLinks.toggle()
            config.clickableLinks = binding.settingsClickableLinks.isChecked
        }
    }

    private fun setupMonospacedFont() {
        binding.settingsMonospacedFont.isChecked = config.monospacedFont
        binding.settingsMonospacedFontHolder.setOnClickListener {
            binding.settingsMonospacedFont.toggle()
            config.monospacedFont = binding.settingsMonospacedFont.isChecked
            updateWidgets()
        }
    }

    private fun setupShowKeyboard() {
        binding.settingsShowKeyboard.isChecked = config.showKeyboard
        binding.settingsShowKeyboardHolder.setOnClickListener {
            binding.settingsShowKeyboard.toggle()
            config.showKeyboard = binding.settingsShowKeyboard.isChecked
        }
    }

    private fun setupShowNotePicker() {
        ensureBackgroundThread {
            val noteCount = notesDB.getNotes().size
            runOnUiThread {
                if (isDestroyed || isFinishing) {
                    return@runOnUiThread
                }
                binding.settingsShowNotePickerHolder.beVisibleIf(noteCount > 1)
            }
        }

        binding.settingsShowNotePicker.isChecked = config.showNotePicker
        binding.settingsShowNotePickerHolder.setOnClickListener {
            binding.settingsShowNotePicker.toggle()
            config.showNotePicker = binding.settingsShowNotePicker.isChecked
        }
    }

    private fun setupShowWordCount() {
        binding.settingsShowWordCount.isChecked = config.showWordCount
        binding.settingsShowWordCountHolder.setOnClickListener {
            binding.settingsShowWordCount.toggle()
            config.showWordCount = binding.settingsShowWordCount.isChecked
        }
    }

    private fun setupEnableLineWrap() {
        binding.settingsEnableLineWrap.isChecked = config.enableLineWrap
        binding.settingsEnableLineWrapHolder.setOnClickListener {
            binding.settingsEnableLineWrap.toggle()
            config.enableLineWrap = binding.settingsEnableLineWrap.isChecked
        }
    }

    private fun setupFontSize() {
        binding.settingsFontSize.text = getFontSizePercentText(config.fontSizePercentage)
        binding.settingsFontSizeHolder.setOnClickListener {
            val items = arrayListOf(
                RadioItem(FONT_SIZE_50_PERCENT, getFontSizePercentText(FONT_SIZE_50_PERCENT)),
                RadioItem(FONT_SIZE_60_PERCENT, getFontSizePercentText(FONT_SIZE_60_PERCENT)),
                RadioItem(FONT_SIZE_75_PERCENT, getFontSizePercentText(FONT_SIZE_75_PERCENT)),
                RadioItem(FONT_SIZE_90_PERCENT, getFontSizePercentText(FONT_SIZE_90_PERCENT)),
                RadioItem(FONT_SIZE_100_PERCENT, getFontSizePercentText(FONT_SIZE_100_PERCENT)),
                RadioItem(FONT_SIZE_125_PERCENT, getFontSizePercentText(FONT_SIZE_125_PERCENT)),
                RadioItem(FONT_SIZE_150_PERCENT, getFontSizePercentText(FONT_SIZE_150_PERCENT)),
                RadioItem(FONT_SIZE_175_PERCENT, getFontSizePercentText(FONT_SIZE_175_PERCENT)),
                RadioItem(FONT_SIZE_200_PERCENT, getFontSizePercentText(FONT_SIZE_200_PERCENT)),
                RadioItem(FONT_SIZE_250_PERCENT, getFontSizePercentText(FONT_SIZE_250_PERCENT)),
                RadioItem(FONT_SIZE_300_PERCENT, getFontSizePercentText(FONT_SIZE_300_PERCENT))
            )

            RadioGroupDialog(this@SettingsActivity, items, config.fontSizePercentage) {
                config.fontSizePercentage = it as Int
                binding.settingsFontSize.text = getFontSizePercentText(config.fontSizePercentage)
                updateWidgets()
            }
        }
    }

    // The percent sign and its place follow the locale
    private fun getFontSizePercentText(fontSizePercentage: Int): String = NumberFormat.getPercentInstance().format(fontSizePercentage / 100.0)

    private fun setupNotebookColumns() {
        binding.settingsNotebookColumns.text = config.notebookColumns.toString()
        binding.settingsNotebookColumnsHolder.setOnClickListener {
            val items = (1..4).map { RadioItem(it, it.toString()) }
            RadioGroupDialog(this@SettingsActivity, ArrayList(items), config.notebookColumns) {
                config.notebookColumns = it as Int
                binding.settingsNotebookColumns.text = config.notebookColumns.toString()
            }
        }
    }

    private fun setupGravity() {
        binding.settingsGravity.text = getGravityText()
        binding.settingsGravityHolder.setOnClickListener {
            val items = listOf(GRAVITY_START, GRAVITY_CENTER, GRAVITY_END).map { RadioItem(it, getGravityOptionLabel(it)) }
            RadioGroupDialog(this@SettingsActivity, ArrayList(items), config.gravity) {
                config.gravity = it as Int
                binding.settingsGravity.text = getGravityText()
                updateWidgets()
            }
        }
    }

    private fun getGravityOptionLabel(gravity: Int): String {
        val leftToRightDirection = TextUtilsCompat.getLayoutDirectionFromLocale(Locale.getDefault()) == ViewCompat.LAYOUT_DIRECTION_LTR
        val leftRightLabels = listOf(R.string.left, R.string.right)
        val startEndLabels = if (leftToRightDirection) {
            leftRightLabels
        } else {
            leftRightLabels.reversed()
        }
        return getString(
            when (gravity) {
                GRAVITY_START -> startEndLabels.first()
                GRAVITY_CENTER -> R.string.center
                else -> startEndLabels.last()
            }
        )
    }

    private fun getGravityText() = getGravityOptionLabel(config.gravity)

    private fun setupCursorPlacement() {
        binding.settingsCursorPlacement.isChecked = config.placeCursorToEnd
        binding.settingsCursorPlacementHolder.setOnClickListener {
            binding.settingsCursorPlacement.toggle()
            config.placeCursorToEnd = binding.settingsCursorPlacement.isChecked
        }
    }

    private fun setupCustomizeWidgetColors() {
        var widgetToCustomize: Widget? = null
        var allWidgetIds = intArrayOf()

        binding.settingsWidgetColorCustomizationHolder.setOnClickListener {
            Intent(this, WidgetConfigureActivity::class.java).apply {
                putExtra(IS_CUSTOMIZING_COLORS, true)
                putExtra(ALL_WIDGET_IDS, allWidgetIds)

                widgetToCustomize?.apply {
                    putExtra(CUSTOMIZED_WIDGET_ID, widgetId)
                    putExtra(CUSTOMIZED_WIDGET_KEY_ID, id)
                    putExtra(CUSTOMIZED_WIDGET_NOTE_ID, noteId)
                    putExtra(CUSTOMIZED_WIDGET_BG_COLOR, widgetBgColor)
                    putExtra(CUSTOMIZED_WIDGET_TEXT_COLOR, widgetTextColor)
                    putExtra(CUSTOMIZED_WIDGET_SHOW_TITLE, widgetShowTitle)
                }

                startActivity(this)
            }
        }

        ensureBackgroundThread {
            val widgets = widgetsDB.getWidgets().filter { it.widgetId != 0 }
            allWidgetIds = widgets.map { it.widgetId }.toIntArray()
            if (widgets.size == 1) {
                widgetToCustomize = widgets.first()
            }
        }
    }

    private fun setupIncognitoMode() {
        binding.settingsUseIncognitoModeHolder.beVisibleIf(isOreoPlus())
        binding.settingsUseIncognitoMode.isChecked = config.useIncognitoMode
        binding.settingsUseIncognitoModeHolder.setOnClickListener {
            binding.settingsUseIncognitoMode.toggle()
            config.useIncognitoMode = binding.settingsUseIncognitoMode.isChecked
        }
    }

    private fun setupNotesExport() {
        binding.settingsExportNotesHolder.setOnClickListener {
            ExportNotesDialog(this) { filename, encrypt ->
                if (encrypt) {
                    BackupPasswordDialog(this, confirm = true, titleRes = R.string.export_encrypted) { password ->
                        pendingExportPassword = password
                        saveDocument.launch(filename)
                    }
                } else {
                    pendingExportPassword = null
                    saveDocument.launch(filename)
                }
            }
        }
    }

    private fun setupNotesImport() {
        binding.settingsImportNotesHolder.setOnClickListener {
            getContent.launch(notesFileType)
        }
    }

    // skippedNotes: notes left out because their locked notebook was not unlocked
    private fun exportNotes(notes: List<Note>, uri: Uri, password: String?, skippedNotes: Int = 0) {
        if (notes.isEmpty()) {
            toast(com.simplemobiletools.commons.R.string.no_entries_for_exporting)
            showSkippedNotesToast(skippedNotes)
        } else {
            ensureBackgroundThread {
                // exportNotes closes the stream and runs the slow PBKDF2 key derivation here, off the main thread
                val result = try {
                    val outputStream = contentResolver.openOutputStream(uri)!!
                    NotesHelper(this).exportNotes(notes, outputStream, password)
                } catch (e: Exception) {
                    showErrorToast(e)
                    ExportResult.EXPORT_FAIL
                }

                runOnUiThread {
                    if (result == ExportResult.EXPORT_OK) {
                        toast(com.simplemobiletools.commons.R.string.exporting_successful)
                        showSkippedNotesToast(skippedNotes)
                    } else {
                        toast(com.simplemobiletools.commons.R.string.exporting_failed)
                    }
                }
            }
        }
    }

    private fun showSkippedNotesToast(skippedNotes: Int) {
        if (skippedNotes > 0) {
            toast(resources.getQuantityString(R.plurals.export_skipped_locked_notebook_notes, skippedNotes, skippedNotes), Toast.LENGTH_LONG)
        }
    }

    // Returns null when the file is larger than maxBytes. The size is counted while reading, a provider can lie about it
    private fun readTextWithLimit(uri: Uri, maxBytes: Int): String? {
        return contentResolver.openInputStream(uri)!!.use { inputStream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val read = inputStream.read(buffer)
                if (read == -1) {
                    break
                }

                total += read
                if (total > maxBytes) {
                    return null
                }
                output.write(buffer, 0, read)
            }
            String(output.toByteArray(), Charsets.UTF_8)
        }
    }

    private fun importNotes(uri: Uri) {
        ensureBackgroundThread {
            try {
                val fileContent = readTextWithLimit(uri, MAX_BACKUP_IMPORT_BYTES)
                if (fileContent == null) {
                    toast(R.string.backup_file_too_large, Toast.LENGTH_LONG)
                    return@ensureBackgroundThread
                }

                when {
                    NotesEncryptionHelper.isPasswordEncrypted(fileContent) -> runOnUiThread {
                        if (isDestroyed || isFinishing) {
                            return@runOnUiThread
                        }
                        BackupPasswordDialog(this, confirm = false, titleRes = R.string.import_encrypted_backup) { password ->
                            // PBKDF2 is slow, decrypt off the main thread
                            ensureBackgroundThread {
                                val jsonString = NotesEncryptionHelper.decrypt(fileContent, password)
                                if (jsonString == null) {
                                    toast(R.string.wrong_password)
                                } else {
                                    parseAndImport(jsonString)
                                }
                            }
                        }
                    }

                    NotesEncryptionHelper.isUnsupportedEncryption(fileContent) -> toast(R.string.unsupported_encrypted_backup)
                    else -> parseAndImport(fileContent)
                }
            } catch (e: Exception) {
                showErrorToast(e)
            }
        }
    }

    // Runs on a background thread
    private fun parseAndImport(jsonString: String) {
        try {
            var notes: List<Note>
            var notebooks: List<Notebook> = emptyList()
            var checklistSorting: List<Int?> = emptyList()
            var checklistItemOrder: List<List<Int>?> = emptyList()
            var settings: BackupSettings? = null
            try {
                val backupData = Json.decodeFromString<BackupData>(jsonString)
                notes = backupData.notes
                notebooks = backupData.notebooks
                checklistSorting = backupData.checklistSorting
                checklistItemOrder = backupData.checklistItemOrder
                settings = backupData.settings
            } catch (e: Exception) {
                notes = Json.decodeFromString<List<Note>>(jsonString)
            }

            if (notes.isEmpty()) {
                toast(com.simplemobiletools.commons.R.string.no_entries_for_importing)
                return
            }
            NotesHelper(this).importNotes(this, notes, notebooks, checklistSorting, checklistItemOrder) { importResult ->
                // Settings change only once the notes made it in
                if (importResult != NotesHelper.ImportResult.IMPORT_FAIL) {
                    settings?.let { applyImportedSettings(it) }
                }
                when (importResult) {
                    NotesHelper.ImportResult.IMPORT_OK -> toast(com.simplemobiletools.commons.R.string.importing_successful)
                    NotesHelper.ImportResult.IMPORT_PARTIAL -> toast(com.simplemobiletools.commons.R.string.importing_some_entries_failed)
                    NotesHelper.ImportResult.IMPORT_NOTHING_NEW -> toast(com.simplemobiletools.commons.R.string.no_new_items)
                    else -> toast(com.simplemobiletools.commons.R.string.importing_failed)
                }
            }
        } catch (_: SerializationException) {
            toast(com.simplemobiletools.commons.R.string.invalid_file_format)
        } catch (_: IllegalArgumentException) {
            toast(com.simplemobiletools.commons.R.string.invalid_file_format)
        } catch (e: Exception) {
            showErrorToast(e)
        }
    }

    private fun applyImportedSettings(settings: BackupSettings) {
        config.autosaveNotes = settings.autosaveNotes
        config.displaySuccess = settings.displaySuccess
        config.clickableLinks = settings.clickableLinks
        config.monospacedFont = settings.monospacedFont
        config.showKeyboard = settings.showKeyboard
        config.showNotePicker = settings.showNotePicker
        config.showWordCount = settings.showWordCount
        config.gravity = settings.gravity
        config.placeCursorToEnd = settings.placeCursorToEnd
        config.enableLineWrap = settings.enableLineWrap
        config.useIncognitoMode = settings.useIncognitoMode
        config.lastCreatedNoteType = settings.lastCreatedNoteType
        config.moveDoneChecklistItems = settings.moveDoneChecklistItems
        config.fontSizePercentage = settings.fontSizePercentage
        config.addNewChecklistItemsTop = settings.addNewChecklistItemsTop
        config.notebookColumns = settings.notebookColumns
    }

    private fun setupEnableAutomaticBackups() {
        binding.settingsBackupsLabel.beVisibleIf(isRPlus())
        binding.settingsEnableAutomaticBackupsHolder.beVisibleIf(isRPlus())
        binding.settingsEnableAutomaticBackups.isChecked = config.autoBackup
        binding.settingsEnableAutomaticBackupsHolder.setOnClickListener {
            val wasBackupDisabled = !config.autoBackup
            if (wasBackupDisabled) {
                ManageAutoBackupsDialog(
                    activity = this,
                    onSuccess = {
                        enableOrDisableAutomaticBackups(true)
                        // Write the first backup now so the user can see it works; it schedules the next one at 6:00
                        runBackupNow()
                    }
                )
            } else {
                cancelScheduledAutomaticBackup()
                enableOrDisableAutomaticBackups(false)
            }
        }
    }

    private fun setupBackupNow() {
        binding.settingsBackupNowHolder.beVisibleIf(isRPlus() && config.autoBackup)
        updateBackupNowState()
        binding.settingsBackupNowHolder.setOnClickListener {
            runBackupNow()
        }
    }

    private fun setupManageAutomaticBackups() {
        binding.settingsManageAutomaticBackupsHolder.beVisibleIf(isRPlus() && config.autoBackup)
        binding.settingsAutomaticBackupsFolder.text = humanizePath(config.autoBackupFolder)
        binding.settingsManageAutomaticBackupsHolder.setOnClickListener {
            ManageAutoBackupsDialog(
                activity = this,
                onSuccess = {
                    scheduleNextAutomaticBackup()
                    binding.settingsAutomaticBackupsFolder.text = humanizePath(config.autoBackupFolder)
                    updateAutomaticBackupsStatus()
                }
            )
        }
    }

    // Automatic backups that were on before backups became encrypted have no password yet
    private fun askForBackupPassword() {
        ManageAutoBackupsDialog(
            activity = this,
            onSuccess = {
                scheduleNextAutomaticBackup()
                binding.settingsAutomaticBackupsFolder.text = humanizePath(config.autoBackupFolder)
                updateAutomaticBackupsStatus()
                runBackupNow()
            }
        )
    }

    private fun enableOrDisableAutomaticBackups(enable: Boolean) {
        config.autoBackup = enable
        binding.settingsEnableAutomaticBackups.isChecked = enable
        binding.settingsBackupNowHolder.beVisibleIf(enable)
        binding.settingsManageAutomaticBackupsHolder.beVisibleIf(enable)
        binding.settingsAutomaticBackupsFolder.text = humanizePath(config.autoBackupFolder)
        updateAutomaticBackupsStatus()
    }

    // The toast from backupNotes reports success or failure, the status line only changes after a written file
    private fun runBackupNow() {
        if (isBackupRunning) {
            return
        }

        if (isAutoBackupPasswordNeeded()) {
            askForBackupPassword()
            return
        }

        isBackupRunning = true
        updateBackupNowState()
        backupNotes(notifySuccess = true) {
            runOnUiThread {
                isBackupRunning = false
                if (isFinishing || isDestroyed) {
                    return@runOnUiThread
                }

                updateBackupNowState()
                updateAutomaticBackupsStatus()
            }
        }
    }

    private fun updateBackupNowState() {
        binding.settingsBackupNowHolder.isEnabled = !isBackupRunning
        binding.settingsBackupNowHolder.alpha = if (isBackupRunning) 0.5f else 1f
    }

    private fun updateAutomaticBackupsStatus() {
        val showStatus = isRPlus() && config.autoBackup
        binding.settingsAutomaticBackupsStatusHolder.beVisibleIf(showStatus)
        if (!showStatus) {
            return
        }

        val lastBackupTime = config.lastAutoBackupTime
        val isMissed = isPreviousAutoBackupMissed()
        // No password, no backup: automatic backups are never written as plain text
        val isPasswordNeeded = isAutoBackupPasswordNeeded()
        binding.settingsAutomaticBackupsLast.text = when {
            isPasswordNeeded -> getString(R.string.backup_password_needed)
            lastBackupTime == 0L -> getString(R.string.no_backup_yet)
            isMissed -> getString(R.string.last_backup_missed, formatAutoBackupTime(lastBackupTime))
            else -> getString(R.string.last_backup, formatAutoBackupTime(lastBackupTime))
        }

        binding.settingsAutomaticBackupsStatusHolder.apply {
            if (isPasswordNeeded) {
                setOnClickListener { askForBackupPassword() }
            } else {
                setOnClickListener(null)
            }
            isClickable = isPasswordNeeded
        }

        val lastBackupColor = if (isMissed || isPasswordNeeded) {
            resources.getColor(com.simplemobiletools.commons.R.color.md_red_700, theme)
        } else {
            getProperTextColor()
        }
        binding.settingsAutomaticBackupsLast.setTextColor(lastBackupColor)
        binding.settingsAutomaticBackupsNext.text = getString(R.string.next_backup, formatAutoBackupTime(getNextAutoBackupTime().millis))
    }

    // "Today 06:00", "Yesterday 06:00", "Tomorrow 06:00" or the full date and time, in the user's date and time format
    private fun formatAutoBackupTime(millis: Long): String {
        val day = LocalDate(millis)
        val today = LocalDate.now()
        val dayLabel = when (day) {
            today -> getString(com.simplemobiletools.commons.R.string.today)
            today.minusDays(1) -> getString(com.simplemobiletools.commons.R.string.yesterday)
            today.plusDays(1) -> getString(com.simplemobiletools.commons.R.string.tomorrow)
            else -> return millis.formatDate(this)
        }

        // Same calendar setup as commons formatDate, so the time reads the same as other dates in the app
        val calendar = Calendar.getInstance(Locale.ENGLISH).apply { timeInMillis = millis }
        return getString(R.string.backup_day_and_time, dayLabel, DateFormat.format(getTimeFormat(), calendar))
    }

    private fun setupUseRecycleBin() {
        binding.settingsUseRecycleBin.isChecked = config.useRecycleBin
        binding.settingsUseRecycleBinHolder.setOnClickListener {
            binding.settingsUseRecycleBin.toggle()
            config.useRecycleBin = binding.settingsUseRecycleBin.isChecked
        }
    }

    private fun setupEmptyRecycleBin() {
        RecycleBinHelper(this).hasItems { hasItems ->
            if (isDestroyed || isFinishing) {
                return@hasItems
            }
            binding.settingsEmptyRecycleBinHolder.beVisibleIf(hasItems)
        }
        binding.settingsEmptyRecycleBinHolder.setOnClickListener {
            ConfirmationDialog(
                this,
                "",
                R.string.empty_recycle_bin_confirm,
                com.simplemobiletools.commons.R.string.delete,
                com.simplemobiletools.commons.R.string.cancel
            ) {
                RecycleBinHelper(this).emptyRecycleBin {
                    toast(R.string.recycle_bin_emptied)
                    binding.settingsEmptyRecycleBinHolder.beGone()
                }
            }
        }
    }
}
