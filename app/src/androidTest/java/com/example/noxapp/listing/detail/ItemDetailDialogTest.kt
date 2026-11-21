// Verifies listing detail rendering, dismissal, and photo gallery paging controls.

package com.example.noxapp.listing.detail

import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.Visibility
import androidx.test.espresso.matcher.ViewMatchers.withEffectiveVisibility
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.noxapp.R
import com.example.noxapp.listing.data.Listing
import com.example.noxapp.map.MapActivity
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.hamcrest.Description
import org.hamcrest.Matchers.containsString
import org.hamcrest.TypeSafeMatcher
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The shared listing detail sheet (opened from Browse and the map): it must render every
 * listing field, page through multi-photo galleries, and hide the paging controls for a
 * single photo. A dialog needs a real activity window, so MapActivity acts as the host;
 * every assertion is scoped to the dialog root with isDialog(), keeping the host's own
 * content out of the matchers.
 */
@RunWith(AndroidJUnit4::class)
class ItemDetailDialogTest {
    @Test
    fun sharedDialogDisplaysListingAndCloses() {
        var sheet: BottomSheetDialog? = null
        ActivityScenario.launch(MapActivity::class.java).use { scenario ->
            scenario.onActivity {
                sheet = ItemDetailDialog.show(it, Listing(
                    title = "Test textbook", price = 24.99, condition = "Used",
                    category = "Books", description = "Engineering", pickupLocation = "Durham College",
                    sellerName = "Sarah K."
                ))
            }
            waitForSheetExpanded(requireNotNull(sheet))
            onView(withId(R.id.detailTitle)).inRoot(isDialog()).check(matches(withText("Test textbook")))
            onView(withId(R.id.detailPrice)).inRoot(isDialog()).check(matches(withText("$24.99")))
            onView(withId(R.id.detailCondition)).inRoot(isDialog()).check(matches(withText("Used")))
            onView(withId(R.id.detailCategory)).inRoot(isDialog()).check(matches(withText("Books")))
            onView(withId(R.id.detailSellerInitial)).inRoot(isDialog()).check(matches(withText("S")))
            onView(withId(R.id.detailSellerName)).inRoot(isDialog()).check(matches(withText(containsString("Sarah K."))))
            onView(withId(R.id.detailSellerRating)).inRoot(isDialog()).check(matches(withText("New seller")))
            onView(withId(R.id.detailDescription)).inRoot(isDialog()).check(matches(withText("Engineering")))
            onView(withId(R.id.detailLocation)).inRoot(isDialog()).check(matches(withText("Pickup: Durham College")))
            onView(withId(R.id.detailClose)).inRoot(isDialog()).perform(click())
            waitForDialogToClose()
        }
    }

    /** Fake URLs never load (no network in this test); the gallery behaviour is view-only. */
    @Test
    fun multiImageGalleryPagesWithArrowsAndCounter() {
        var sheet: BottomSheetDialog? = null
        ActivityScenario.launch(MapActivity::class.java).use { scenario ->
            scenario.onActivity {
                sheet = ItemDetailDialog.show(it, Listing(
                    title = "Camera kit", price = 120.0, condition = "Used",
                    category = "Electronics", description = "Three photos",
                    pickupLocation = "Library", sellerName = "Alex M.",
                    imageUrls = listOf(
                        "https://example.com/one.jpg",
                        "https://example.com/two.jpg",
                        "https://example.com/three.jpg"
                    )
                ))
            }
            waitForSheetExpanded(requireNotNull(sheet))
            onView(withId(R.id.detailMediaCounter)).inRoot(isDialog())
                .check(matches(withText("1 / 3")))
            waitForPagerLaidOut()
            onView(withId(R.id.detailMediaNext)).inRoot(isDialog()).perform(click())
            waitForCounter("2 / 3")
            onView(withId(R.id.detailMediaPrev)).inRoot(isDialog()).perform(click())
            waitForCounter("1 / 3")
            onView(withId(R.id.detailClose)).inRoot(isDialog()).perform(click())
            waitForDialogToClose()
        }
    }

    @Test
    fun singleImageShowsGalleryButHidesControls() {
        var sheet: BottomSheetDialog? = null
        ActivityScenario.launch(MapActivity::class.java).use { scenario ->
            scenario.onActivity {
                sheet = ItemDetailDialog.show(it, Listing(
                    title = "Desk lamp", sellerName = "Alex M.",
                    imageUrls = listOf("https://example.com/lamp.jpg")
                ))
            }
            waitForSheetExpanded(requireNotNull(sheet))
            onView(withId(R.id.detailMediaPager)).inRoot(isDialog())
                .check(matches(withEffectiveVisibility(Visibility.VISIBLE)))
            listOf(
                R.id.detailMediaCounter,
                R.id.detailMediaPrev,
                R.id.detailMediaNext,
                R.id.detailMediaThumbnails
            ).forEach { id ->
                onView(withId(id)).inRoot(isDialog())
                    .check(matches(withEffectiveVisibility(Visibility.GONE)))
            }
            onView(withId(R.id.detailClose)).inRoot(isDialog()).perform(click())
            waitForDialogToClose()
        }
    }

    // Espresso checks once after idling; a dialog dismissal or pager callback can land a frame
    // later on a busy emulator, so poll the same assertion briefly instead of flaking.
    private fun waitUntil(assertion: () -> Unit) {
        val deadline = SystemClock.uptimeMillis() + 3_000
        var failure: Throwable? = null
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                assertion()
                return
            } catch (t: Throwable) {
                failure = t
                SystemClock.sleep(50)
            }
        }
        throw failure ?: AssertionError("Dialog state did not settle")
    }

    // Clicks sent while the bottom sheet is still expanding get swallowed by its animation,
    // so every test waits for the sheet to reach its settled state before interacting.
    private fun waitForSheetExpanded(sheet: BottomSheetDialog) = waitUntil {
        if (sheet.behavior.state != BottomSheetBehavior.STATE_EXPANDED) {
            throw AssertionError("Sheet state is ${sheet.behavior.state}")
        }
    }

    private fun waitForPagerLaidOut() = waitUntil {
        onView(withId(R.id.detailMediaPager)).inRoot(isDialog()).check(matches(laidOut()))
    }

    private fun laidOut() = object : TypeSafeMatcher<View>() {
        override fun describeTo(description: Description) {
            description.appendText("view has been measured and laid out")
        }

        override fun matchesSafely(view: View): Boolean = view.width > 0 && view.height > 0
    }

    private fun waitForCounter(text: String) = waitUntil {
        onView(withId(R.id.detailMediaCounter)).inRoot(isDialog())
            .check(matches(withText(text)))
    }

    private fun waitForDialogToClose() = waitUntil {
        onView(withId(R.id.detailTitle)).check(doesNotExist())
    }
}
