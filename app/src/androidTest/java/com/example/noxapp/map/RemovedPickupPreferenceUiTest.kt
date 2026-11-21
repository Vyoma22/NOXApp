// Verifies the removed save-pickup-preference action remains absent from the map.

package com.example.noxapp.map

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Guards the removal of the "save pickup preference" action from the map screen: the button
 * must stay gone so students cannot store a preference that nothing reads anymore.
 */
@RunWith(AndroidJUnit4::class)
class RemovedPickupPreferenceUiTest {
    @Test
    fun mapActivityOmitsSavePreferenceAction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(context, MapActivity::class.java)
            .putExtra(MapActivity.EXTRA_CENTER_LAT, 43.9483414)
            .putExtra(MapActivity.EXTRA_CENTER_LNG, -78.8982025)
            .putExtra(MapActivity.EXTRA_RADIUS_KM, 3.5)

        ActivityScenario.launch<MapActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                // The id no longer exists in R, so it cannot be referenced at compile time:
                // look it up by name at runtime, where 0 means the resource is absent.
                val actionId = activity.resources.getIdentifier("savePreferenceButton", "id", activity.packageName)
                assertTrue("savePreferenceButton must be removed", actionId == 0)
            }
        }
    }
}
