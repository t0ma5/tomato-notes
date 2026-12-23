package tomato.notes

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.simplemobiletools.commons.helpers.PROTECTION_NONE
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import tomato.notes.databases.NotesDatabase
import tomato.notes.models.Note
import tomato.notes.models.NoteType
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// Base of the tests that need Android: they run on the computer with Robolectric, no phone or emulator.
// SQLite is the real one, so the queries and the database updates run as they do on a phone.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
abstract class NotesTest {
    protected val context: Context get() = ApplicationProvider.getApplicationContext()

    private val executor = Executors.newSingleThreadExecutor()

    // Room refuses to run on the main thread, which is the thread the tests run on
    protected fun <T> inBackground(block: () -> T): T = executor.submit(Callable { block() }).get(60, TimeUnit.SECONDS)

    protected fun note(
        title: String,
        value: String = "",
        type: NoteType = NoteType.TYPE_TEXT,
        protectionType: Int = PROTECTION_NONE,
        protectionHash: String = ""
    ) = Note(null, title, value, type, "", protectionType, protectionHash)

    // The app keeps one database for as long as it runs. Every test needs its own, so close and forget it.
    protected fun closeDatabase() {
        val field = NotesDatabase::class.java.getDeclaredField("db").apply { isAccessible = true }
        (field.get(null) as NotesDatabase?)?.close()
        field.set(null, null)
    }

    @After
    fun tearDown() {
        inBackground { closeDatabase() }
        executor.shutdown()
    }
}
