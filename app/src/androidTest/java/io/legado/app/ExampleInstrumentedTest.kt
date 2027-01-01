package io.legado.app

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented test, which will execute on an Android device.
 *
 * See [testing documentation](http://d.android.com/tools/testing).
 */
@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun testContentProvider() {
        // Context of the app under test.
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val uri = Uri.parse("content://${appContext.packageName}.readerProvider/bookSources/query")
        appContext.contentResolver.query(uri, null, null, null, null).use { cursor ->
            assertTrue(requireNotNull(cursor).moveToFirst())
            assertTrue(cursor.getString(0).isNotBlank())
        }
    }
}
