package enterprises.legitimate.rabbitears

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkManagerStartTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun noInitializerStartsWorkManagerWithTheProcess() {
        val provider =
            context.packageManager.getProviderInfo(
                ComponentName(context, "androidx.startup.InitializationProvider"),
                PackageManager.GET_META_DATA,
            )
        assertFalse(
            provider.metaData?.keySet().orEmpty().contains("androidx.work.WorkManagerInitializer"),
        )
    }

    @Test
    fun workManagerStartsOnFirstUse() {
        assertNotNull(WorkManager.getInstance(context))
    }
}
