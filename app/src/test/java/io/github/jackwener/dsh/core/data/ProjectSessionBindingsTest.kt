package io.github.jackwener.dsh.core.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Suppress("DEPRECATION") @SQLiteMode(SQLiteMode.Mode.LEGACY)
class ProjectSessionBindingsTest {
    private lateinit var context: Context
    private lateinit var file: File

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        file = File(context.filesDir, "workspace-sessions.json")
        file.delete()
    }

    @Test fun aBindingIsOnlyValidForTheDirectoryItWasMadeIn() {
        val store = ProjectSessionBindings(context)
        assertNull(store.sessionFor("w1", "/sdcard/A"))
        store.bind("w1", "/sdcard/A", "s-1")
        assertEquals("s-1", store.sessionFor("w1", "/sdcard/A"))
        // The workspace was edited to another folder: the old conversation must not follow it.
        assertNull(store.sessionFor("w1", "/sdcard/B"))
        // …and the binding survives a new instance (a fresh app process reads the same file).
        assertEquals("s-1", ProjectSessionBindings(context).sessionFor("w1", "/sdcard/A"))
    }

    @Test fun rebindingReplacesTheProjectsConversationAndOthersStay() {
        val store = ProjectSessionBindings(context)
        store.bind("w1", "/sdcard/A", "s-1")
        store.bind("w2", "/sdcard/B", "s-2")
        store.bind("w1", "/sdcard/A", "s-3")
        assertEquals("s-3", store.sessionFor("w1", "/sdcard/A"))
        assertEquals("s-2", store.sessionFor("w2", "/sdcard/B"))
    }

    @Test fun forgettingOneWorkspaceKeepsTheRest() {
        val store = ProjectSessionBindings(context)
        store.bind("w1", "/sdcard/A", "s-1")
        store.bind("w2", "/sdcard/B", "s-2")
        store.forget("w1")
        assertNull(store.sessionFor("w1", "/sdcard/A"))
        assertEquals("s-2", store.sessionFor("w2", "/sdcard/B"))
        // Forgetting an unknown id is a no-op, not a wipe.
        ProjectSessionBindings(context).forget("missing")
        assertEquals("s-2", store.sessionFor("w2", "/sdcard/B"))
    }

    @Test fun anUnreadableFileIsNoBindingAndDoesNotBlockANewOne() {
        file.writeText("{ this is not a list")
        val store = ProjectSessionBindings(context)
        assertNull(store.sessionFor("w1", "/sdcard/A"))
        store.bind("w1", "/sdcard/A", "s-1")
        assertEquals("s-1", ProjectSessionBindings(context).sessionFor("w1", "/sdcard/A"))
    }

    @Test fun blankEntriesAreIgnored() {
        file.writeText("""[{"workspaceId":"w1","path":"/sdcard/A","sessionId":""},{"workspaceId":"w2","path":"","sessionId":"s-2"}]""")
        val store = ProjectSessionBindings(context)
        assertNull(store.sessionFor("w1", "/sdcard/A"))
        assertNull(store.sessionFor("w2", ""))
    }
}