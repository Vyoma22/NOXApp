// Verifies map area results, state restoration, navigation, and control reachability.

package com.example.noxapp.map

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.view.KeyEvent
import android.view.View
import androidx.test.espresso.action.ViewActions.pressKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBackUnconditionally
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.noxapp.R
import org.hamcrest.Matchers.not
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The map screen's contract with Browse: the chosen area travels back as an activity result.
 * Back alone returns no selection, "Search this area" returns the current centre and radius,
 * and tab navigation hands the area back before leaving. launchActivityForResult captures
 * exactly the result Browse consumes, and the layout tests keep the controls reachable.
 */
@RunWith(AndroidJUnit4::class)
class MapActivityTest {
    // Seeding a known campus centre and radius keeps the assertions independent of the
    // device's location and of whatever Browse last stored.
    private fun mapIntent() = Intent(ApplicationProvider.getApplicationContext(), MapActivity::class.java)
        .putExtra(MapActivity.EXTRA_CENTER_LAT, 43.9483414)
        .putExtra(MapActivity.EXTRA_CENTER_LNG, -78.8982025)
        .putExtra(MapActivity.EXTRA_RADIUS_KM, 3.5)

    @Test
    fun untouchedBackReturnsNoSelection() {
        ActivityScenario.launchActivityForResult<MapActivity>(mapIntent()).use { scenario ->
            onView(withId(R.id.radiusLabel)).check(matches(withText("Radius: 3.5 km")))
            // Back finishes the map, so use pressBackUnconditionally: plain pressBack would
            // fail its "activity still running" check on a screen that is meant to close.
            pressBackUnconditionally()
            assertEquals(Activity.RESULT_OK, scenario.result.resultCode)
            assertFalse(scenario.result.resultData.getBooleanExtra(MapActivity.EXTRA_HAS_SELECTION, true))
        }
    }

    @Test
    fun browseAreaReturnsCurrentAreaAfterRecreation() {
        ActivityScenario.launchActivityForResult<MapActivity>(mapIntent()).use { scenario ->
            scenario.recreate()
            onView(withId(R.id.radiusLabel)).check(matches(withText("Radius: 3.5 km")))
            onView(withId(R.id.searchAreaButton)).perform(click())
            val result = scenario.result.resultData
            assertTrue(result.getBooleanExtra(MapActivity.EXTRA_HAS_SELECTION, false))
            assertEquals(3.5, result.getDoubleExtra(MapActivity.EXTRA_RADIUS_KM, 0.0), 0.0)
            assertEquals(43.9483414, result.getDoubleExtra(MapActivity.EXTRA_CENTER_LAT, 0.0), 0.0001)
        }
    }

    @Test
    fun landscapeKeepsAreaActionReachable() {
        ActivityScenario.launchActivityForResult<MapActivity>(mapIntent()).use { scenario ->
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            onView(withId(R.id.mapItemsScroll)).check { view, error ->
                if (error != null) throw error
                assertTrue("Area panel must expose a complete touch target",
                    view.height - view.paddingTop >= 48 * view.resources.displayMetrics.density)
            }
            onView(withId(R.id.searchAreaButton)).perform(click())
            assertTrue(scenario.result.resultData.getBooleanExtra(MapActivity.EXTRA_HAS_SELECTION, false))
        }
    }

    @Test
    fun keyboardSliderSelectionSurvivesRecreation() {
        ActivityScenario.launchActivityForResult<MapActivity>(mapIntent()).use { scenario ->
            // DPAD key events only reach the focused view, and the slider is not focusable in
            // touch mode by default, so focus it explicitly before pressing a key.
            scenario.onActivity {
                it.findViewById<View>(R.id.radiusSlider).apply {
                    isFocusableInTouchMode = true
                    assertTrue(requestFocus())
                }
            }
            onView(withId(R.id.radiusSlider)).perform(pressKey(KeyEvent.KEYCODE_DPAD_RIGHT))
            onView(withId(R.id.radiusLabel)).check(matches(withText("Radius: 4 km")))
            scenario.recreate()
            onView(withId(R.id.searchAreaButton)).perform(click())
            assertTrue(scenario.result.resultData.getBooleanExtra(MapActivity.EXTRA_HAS_SELECTION, false))
            assertEquals(4.0, scenario.result.resultData.getDoubleExtra(MapActivity.EXTRA_RADIUS_KM, 0.0), 0.0)
        }
    }

    @Test
    fun radiusChangeAloneDoesNotApplyBrowseFilter() {
        ActivityScenario.launchActivityForResult<MapActivity>(mapIntent()).use { scenario ->
            // Same focus setup as the keyboard test above: key events need a focused slider.
            scenario.onActivity {
                it.findViewById<View>(R.id.radiusSlider).apply {
                    isFocusableInTouchMode = true
                    assertTrue(requestFocus())
                }
            }
            onView(withId(R.id.radiusSlider)).perform(pressKey(KeyEvent.KEYCODE_DPAD_RIGHT))
            pressBackUnconditionally()
            assertFalse(scenario.result.resultData.getBooleanExtra(MapActivity.EXTRA_HAS_SELECTION, true))
        }
    }

    @Test
    fun profileNavigationReturnsAreaBeforeOpeningProfile() {
        ActivityScenario.launchActivityForResult<MapActivity>(mapIntent()).use { scenario ->
            onView(withId(R.id.navProfile)).perform(click())
            assertEquals(Activity.RESULT_OK, scenario.result.resultCode)
            assertEquals("profile", scenario.result.resultData.getStringExtra("navigation"))
            assertFalse(scenario.result.resultData.getBooleanExtra(MapActivity.EXTRA_HAS_SELECTION, true))
            assertEquals(3.5, scenario.result.resultData.getDoubleExtra(MapActivity.EXTRA_RADIUS_KM, 0.0), 0.0)
        }
    }

    @Test
    fun homeNavigationReturnsAreaBeforeClearingBrowse() {
        ActivityScenario.launchActivityForResult<MapActivity>(mapIntent()).use { scenario ->
            onView(withId(R.id.navHome)).perform(click())
            assertEquals(Activity.RESULT_OK, scenario.result.resultCode)
            assertEquals("home", scenario.result.resultData.getStringExtra("navigation"))
        }
    }

    @Test
    fun browseModeRemovesBottomItemList() {
        ActivityScenario.launchActivityForResult<MapActivity>(mapIntent()).use {
            onView(withText("Items in This Area")).check(doesNotExist())
            onView(withText("See all ›")).check(doesNotExist())
        }
    }

    @Test
    fun searchAndMyLocationShareTopBarWithBack() {
        ActivityScenario.launchActivityForResult<MapActivity>(mapIntent()).use { scenario ->
            scenario.onActivity {
                val back = it.findViewById<View>(R.id.mapBackButton)
                val search = it.findViewById<View>(R.id.locationSearchInput)
                val myLocation = it.findViewById<View>(R.id.myLocationButton)
                assertSame(back.parent, search.parent)
                assertSame(search.parent, myLocation.parent)
            }
        }
    }

    @Test
    fun searchAreaIsGroupedBelowRadiusSlider() {
        ActivityScenario.launchActivityForResult<MapActivity>(mapIntent()).use { scenario ->
            scenario.onActivity {
                val card = it.findViewById<View>(R.id.radiusCard)
                val slider = card.findViewById<View>(R.id.radiusSlider)
                val action = card.findViewById<View>(R.id.searchAreaButton)
                assertTrue("Search action must be in the radius card", action != null)
                assertTrue("Search action must be below the slider", action.top >= slider.bottom)
            }
        }
    }

    @Test
    fun centerPinTargetsViewportCenterInBothOrientations() {
        ActivityScenario.launchActivityForResult<MapActivity>(mapIntent()).use { scenario ->
            for (orientation in listOf(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)) {
                scenario.onActivity { it.requestedOrientation = orientation }
                onView(withContentDescription("Map center")).check(matches(isDisplayed()))
                scenario.onActivity {
                    val map = it.findViewById<View>(R.id.campusMap)
                    val pin = it.findViewById<View>(R.id.mapCenterPin)
                    assertEquals(map.x + map.width / 2f, pin.x + pin.width / 2f, 1f)
                    // The pin's tip (its bottom edge), not its middle, marks the targeted
                    // point, so the tip is what must sit on the viewport centre.
                    assertEquals(map.y + map.height / 2f, pin.y + pin.height, 1f)
                    assertFalse("The pin must not intercept map gestures", pin.isClickable)
                }
            }
        }
    }
}
