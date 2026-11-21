// Displays the signed-in student's profile with personal, saved, and sold listing tabs.

package com.example.noxapp.profile

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.example.noxapp.R
import com.example.noxapp.core.NavTab
import com.example.noxapp.core.SaveToggle
import com.example.noxapp.core.applyEdgeToEdgeInsets
import com.example.noxapp.core.checkAccessOnStart
import com.example.noxapp.core.wireTabBar
import com.example.noxapp.listing.detail.ItemDetailDialog
import com.example.noxapp.listing.data.Listing
import com.example.noxapp.listing.data.ListingRepo
import com.example.noxapp.listing.adapters.ListingAdapter
import com.example.noxapp.settings.SettingsActivity
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Job

/**
 * The signed-in student's own profile: identity header, stats and three grids (My listings,
 * Saved, Sold). It reads the private `users/{uid}` document, so unlike [SellerProfileActivity]
 * it can see the account's savedItemIds; sold listings get their own tab so the active grid
 * only shows items still available.
 */
class ProfileActivity : AppCompatActivity() {

    private lateinit var profileAdapter: ListingAdapter
    private lateinit var refreshLayout: SwipeRefreshLayout
    private lateinit var avatarInitial: TextView
    private lateinit var nameText: TextView
    private lateinit var schoolText: TextView
    private lateinit var listingsCountText: TextView
    private lateinit var savedCountText: TextView
    private lateinit var emptyNotice: TextView
    private lateinit var errorState: View
    private lateinit var tabMyListings: Button
    private lateinit var tabSaved: Button
    private lateinit var tabSold: Button

    private var allListings: List<Listing> = emptyList()
    private var userSavedIds: Set<String> = emptySet()
    private var currentTab = Tab.MY_LISTINGS
    private var accessJob: Job? = null
    private var listingsLoaded = false
    private var listingsError = false

    // Shared optimistic save/unsave: the heart flips immediately, the Firestore write runs in
    // the background, and a failed write calls applySavedLocally again to roll the heart back.
    private val saveToggle = SaveToggle(
        this, R.id.profileRoot, R.id.profileBottomNav,
        R.string.browse_saved, R.string.browse_unsaved, ::applySavedLocally
    )

    /** The three grids: own unsold listings, hearted listings, and own sold listings. */
    private enum class Tab { MY_LISTINGS, SAVED, SOLD }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_profile)

        applyEdgeToEdgeInsets(R.id.profileRoot, R.id.profileBottomNav)

        // The tab is saved by enum name, not ordinal, so reordering Tab cannot silently restore
        // the wrong tab after rotation.
        savedInstanceState?.getString(STATE_TAB)?.let { saved ->
            currentTab = Tab.entries.firstOrNull { it.name == saved } ?: Tab.MY_LISTINGS
        }

        bindViews()
        bindImmediateAuthHeader()
        setupRecyclerView()
        setupTabs()
        styleTabs()
        setupBottomNav()
        setupRefresh()

        findViewById<ImageButton>(R.id.profileSettingsButton).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    override fun onStart() {
        super.onStart()
        // Re-run the access gate on every foreground entry (the account may have expired or been
        // signed out elsewhere); cancelling first keeps two gates from racing.
        accessJob?.cancel()
        accessJob = checkAccessOnStart { loadUserProfile() }
    }

    override fun onStop() {
        accessJob?.cancel()
        super.onStop()
    }

    private fun bindViews() {
        refreshLayout = findViewById(R.id.profileRefresh)
        avatarInitial = findViewById(R.id.profileAvatarInitial)
        nameText = findViewById(R.id.profileNameText)
        schoolText = findViewById(R.id.profileSchoolText)
        listingsCountText = findViewById(R.id.statListingsCount)
        savedCountText = findViewById(R.id.statSavedCount)
        emptyNotice = findViewById(R.id.profileEmptyNotice)
        errorState = findViewById(R.id.profileErrorState)
        tabMyListings = findViewById(R.id.tabMyListings)
        tabSaved = findViewById(R.id.tabSaved)
        tabSold = findViewById(R.id.tabSold)
    }

    private fun bindImmediateAuthHeader() {
        // FirebaseAuth already has a name locally, so show it now instead of leaving the header
        // blank while the Firestore profile loads; the email's local part is the last resort.
        val user = FirebaseAuth.getInstance().currentUser ?: return
        val initialName = user.displayName?.takeIf { it.isNotBlank() }
            ?: user.email?.substringBefore("@").orEmpty()
        if (initialName.isNotBlank() && nameText.text.isNullOrEmpty()) {
            nameText.text = initialName
            avatarInitial.text = initialName.take(1).uppercase()
        }
    }

    private fun setupRecyclerView() {
        val recycler = findViewById<RecyclerView>(R.id.profileRecyclerView)
        profileAdapter = ListingAdapter(
            emptyList(),
            userSavedIds,
            onFavoriteClick = { listing, shouldSave -> saveToggle.toggle(listing, shouldSave) },
            onItemClick = { listing ->
                ItemDetailDialog.show(this, listing) { loadUserProfile() }
            }
        )
        recycler.layoutManager = GridLayoutManager(this, 2)
        recycler.adapter = profileAdapter
    }

    private fun applySavedLocally(listingId: String, saved: Boolean) {
        // Called by SaveToggle for both the optimistic flip and the rollback on a failed write.
        userSavedIds = if (saved) userSavedIds + listingId else userSavedIds - listingId
        profileAdapter.updateSavedIds(userSavedIds)
        savedCountText.text = userSavedIds.size.toString()
        // Only the Saved tab's membership depends on the id set; other tabs just need the hearts.
        if (currentTab == Tab.SAVED) renderCurrentTab()
    }

    private fun setupRefresh() {
        refreshLayout.setOnRefreshListener { loadUserProfile() }
        findViewById<Button>(R.id.profileErrorRetry).setOnClickListener { loadUserProfile() }
    }

    private fun loadUserProfile() {
        val currentUser = FirebaseAuth.getInstance().currentUser
        val uid = currentUser?.uid
        if (uid == null) {
            refreshLayout.isRefreshing = false
            return
        }

        listingsError = false
        errorState.isVisible = false
        if (!listingsLoaded) emptyNotice.isVisible = false

        ListingRepo.getUserProfile(uid) { profile ->
            if (isActivityGone()) return@getUserProfile

            val fallbackName = currentUser.displayName?.takeIf { it.isNotBlank() }
                ?: currentUser.email?.substringBefore("@").orEmpty()
            val name = profile?.displayName?.takeIf { it.isNotBlank() } ?: fallbackName

            nameText.text = name
            avatarInitial.text = name.take(1).uppercase()

            val school = profile?.school.orEmpty()
            val gradInfo = profile?.gradYear?.let { " • Class of $it" }.orEmpty()
            schoolText.text = "$school$gradInfo"

            if (profile != null) {
                // savedItemIds lives in the private account document, which only this screen
                // (the owner) may read; it is the source of truth for the Saved tab and hearts.
                userSavedIds = profile.savedItemIds.toSet()
                profileAdapter.updateSavedIds(userSavedIds)
                savedCountText.text = userSavedIds.size.toString()
            }

            loadListings(uid)
        }
    }

    private fun loadListings(uid: String) {
        ListingRepo.loadAllListings(
            onSuccess = { listings ->
                if (isActivityGone()) return@loadAllListings
                // Sort client-side: legacy documents store createdAt as a Number and newer ones
                // as a Timestamp, and Firestore orders the two types separately, so its orderBy
                // cannot interleave them correctly.
                allListings = listings.sortedByDescending { it.createdAt }
                listingsLoaded = true
                listingsError = false
                refreshLayout.isRefreshing = false
                errorState.isVisible = false
                // The header stat counts everything the student posted, sold included.
                listingsCountText.text = allListings.count { it.sellerId == uid }.toString()
                renderCurrentTab()
            },
            onError = {
                if (isActivityGone()) return@loadAllListings
                allListings = emptyList()
                listingsLoaded = false
                listingsError = true
                profileAdapter.updateList(emptyList())
                emptyNotice.isVisible = false
                errorState.isVisible = true
                refreshLayout.isRefreshing = false
            }
        )
    }

    private fun setupTabs() {
        tabMyListings.setOnClickListener { selectTab(Tab.MY_LISTINGS) }
        tabSaved.setOnClickListener { selectTab(Tab.SAVED) }
        tabSold.setOnClickListener { selectTab(Tab.SOLD) }
    }

    private fun selectTab(tab: Tab) {
        if (currentTab == tab) return
        currentTab = tab
        styleTabs()
        renderCurrentTab()
    }

    private fun styleTabs() {
        val tabs = listOf(
            tabMyListings to Tab.MY_LISTINGS,
            tabSaved to Tab.SAVED,
            tabSold to Tab.SOLD
        )
        tabs.forEach { (button, tab) ->
            val selected = tab == currentTab
            button.backgroundTintList = ContextCompat.getColorStateList(
                this, if (selected) R.color.nox_primary_green else R.color.nox_chip_bg
            )
            button.setTextColor(
                ContextCompat.getColor(this, if (selected) R.color.white else R.color.nox_dark_green)
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_TAB, currentTab.name)
        super.onSaveInstanceState(outState)
    }

    private fun renderCurrentTab() {
        val uid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
        // One loaded list feeds all three tabs: own unsold, hearted (any seller), own sold.
        val itemsToDisplay = when (currentTab) {
            Tab.MY_LISTINGS -> allListings.filter { it.sellerId == uid && !it.sold }
            Tab.SAVED -> allListings.filter { userSavedIds.contains(it.id) }
            Tab.SOLD -> allListings.filter { it.sellerId == uid && it.sold }
        }

        profileAdapter.updateList(itemsToDisplay)
        // Only claim "empty" after a successful load, so loading or error states never show it.
        emptyNotice.isVisible = listingsLoaded && !listingsError && itemsToDisplay.isEmpty()
    }

    private fun setupBottomNav() {
        // Re-tapping the current tab resets to the first sub-tab and scrolls to the top,
        // matching the tab-bar behavior on the other main screens.
        wireTabBar(R.id.profileBottomNav, NavTab.PROFILE, onReselect = {
            selectTab(Tab.MY_LISTINGS)
            findViewById<NestedScrollView>(R.id.profileScroll)?.smoothScrollTo(0, 0)
        })
    }

    // Firestore callbacks arrive asynchronously; skip them once the activity is going away so
    // they never touch dead views.
    private fun isActivityGone(): Boolean = isDestroyed || isFinishing

    companion object {
        private const val STATE_TAB = "profile.tab"
    }
}