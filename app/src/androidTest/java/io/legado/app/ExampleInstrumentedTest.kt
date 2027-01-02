package io.legado.app

import android.content.Context
import android.content.pm.PackageManager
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
    fun appDoesNotExportContentProviders() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val info = appContext.packageManager.getPackageInfo(
            appContext.packageName, PackageManager.GET_PROVIDERS
        )
        assertTrue(info.providers.orEmpty().none { it.exported })
    }
}
