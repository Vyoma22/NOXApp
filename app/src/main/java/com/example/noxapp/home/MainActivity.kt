// Displays Home's searchable category feed with featured and recent listing carousels.

package com.example.noxapp.home

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.addTextChangedListener
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.example.noxapp.R
import com.example.noxapp.browse.BrowseActivity
import com.example.noxapp.core.NavTab
import com.example.noxapp.core.PermissionHelper
import com.example.noxapp.core.SaveToggle
import com.example.noxapp.core.applyEdgeToEdgeInsets
import com.example.noxapp.core.checkAccessOnStart
import com.example.noxapp.core.wireTabBar
import com.example.noxapp.home.adapters.CategoryAdapter
import com.example.noxapp.listing.data.CategoryCatalog
import com.example.noxapp.listing.detail.ItemDetailDialog
import com.example.noxapp.listing.data.Listing
import com.example.noxapp.listing.data.ListingRepo
import com.example.noxapp.listing.adapters.ListingAdapter
import com.example.noxapp.postlisting.PostListingActivity
import com.google.android.material.card.MaterialCardView
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Job
import java.util.Locale

/**
 * The Home screen: a greeting, a category chip row, and two horizontal carousels (Featured
 * and Recent) built from one in-memory master list of public listings. Category selection
 * and the live search box filter that list locally and feed both carousels; nothing is
 * re-queried per keystroke. Category, query and scroll position survive rotation via the
 * saved instance state, and a silent refresh on resume picks up changes from other screens.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var featuredAdapter: ListingAdapter
    private lateinit var recentAdapter: ListingAdapter

    private lateinit var mainScroll: NestedScrollView
    private lateinit var homeRefresh: SwipeRefreshLayout
    private lateinit var searchBar: EditText
    private lateinit var featuredSection: ViewGroup
    private lateinit var recentSection: ViewGroup
    private lateinit var homeLoading: View
    private lateinit var homeErrorState: View
    private lateinit var homeEmptyState: ViewGroup

    private var allMasterListings: List<Listing> = emptyList()
    private var currentCategory: String = "All"
    private var currentSearchQuery: String = ""
    private var userSavedIds: MutableSet<String> = mutableSetOf()
    private var listingsLoaded = false
    private var pendingScrollY: Int? = null
    private var accessJob: Job? = null

    private val saveToggle = SaveToggle(
        this, R.id.main, R.id.bottomNavBar,
        R.string.saved_to_profile, R.string.removed_from_saved, ::applySavedLocally
    )

    // Activity-result launchers must exist before the Activity reaches STARTED, so they
    // are registered as properties rather than inside onCreate.
    private val voiceSearchLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
            if (!spoken.isNullOrEmpty()) {
                searchBar.setText(spoken)
                searchBar.setSelection(spoken.length)
            } else {
                Toast.makeText(this, "No speech recognized.", Toast.LENGTH_SHORT).show()
            }
        }

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                launchVoiceSearch()
            } else {
                // "Don't ask again" suppresses the system prompt, so send the user to
                // Settings instead of offering a retry that would silently do nothing.
                val permanent = PermissionHelper.isPermanentlyDenied(
                    this,
                    arrayOf(Manifest.permission.RECORD_AUDIO)
                )
                PermissionHelper.showDeniedDialog(
                    activity = this,
                    title = "Microphone Permission Needed",
                    message = if (permanent) {
                        "Microphone access is disabled. Enable it in Settings to use voice search, or type your search instead."
                    } else {
                        "NOX needs microphone access to search listings with your voice."
                    },
                    permanentlyDenied = permanent,
                    onRetry = { startVoiceSearchWithPermission() }
                )
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        applyEdgeToEdgeInsets(R.id.main, R.id.bottomNavBar, R.id.mainScroll)

        bindViews()
        setupUserGreeting()
        setupCategories()
        setupListingFeeds()
        setupNavigationAndActions()
        setupLiveSearch()

        restoreState(savedInstanceState)
        loadListingData()
    }

    private fun bindViews() {
        mainScroll = findViewById(R.id.mainScroll)
        homeRefresh = findViewById(R.id.homeRefresh)
        searchBar = findViewById(R.id.searchBar)
        featuredSection = findViewById(R.id.featuredSection)
        recentSection = findViewById(R.id.recentSection)
        homeLoading = findViewById(R.id.homeLoading)
        homeErrorState = findViewById(R.id.homeErrorState)
        homeEmptyState = findViewById(R.id.homeEmptyState)
    }

    private fun setupUserGreeting() {
        val welcomeTextView = findViewById<TextView>(R.id.welcomeTextView)
        val user = FirebaseAuth.getInstance().currentUser ?: return
        // Prefer the profile's first name; fall back to the email local part, then a
        // generic label, so the greeting is never blank even without a profile doc.
        ListingRepo.getUserProfile(user.uid) { profile ->
            if (isDestroyed || isFinishing) return@getUserProfile
            val name = profile?.displayName?.substringBefore(" ")
                ?: user.email?.substringBefore("@")
                ?: "Student"
            welcomeTextView.text = getString(R.string.home_greeting, name)
        }
    }

    private fun setupCategories() {
        categoryAdapter = CategoryAdapter(CategoryCatalog.homeRow()) { selected ->
            currentCategory = selected.name
            applyFilters()
        }
        findViewById<RecyclerView>(R.id.categoryRecyclerView).apply {
            layoutManager = LinearLayoutManager(this@MainActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = categoryAdapter
        }
    }

    private fun setupListingFeeds() {
        val onHeartToggle: (Listing, Boolean) -> Unit = { listing, shouldSave ->
            saveToggle.toggle(listing, shouldSave)
        }
        val onItemClick: (Listing) -> Unit = { listing ->
            ItemDetailDialog.show(this, listing) { loadListingData(showSpinner = false) }
        }

        // Both carousels share one saved-id set, so hearting an item in Featured is
        // instantly reflected in Recent (the same listing can appear in both).
        featuredAdapter = ListingAdapter(emptyList(), userSavedIds, onHeartToggle, onItemClick)
        recentAdapter = ListingAdapter(emptyList(), userSavedIds, onHeartToggle, onItemClick)

        listOf(
            R.id.featuredRecyclerView to featuredAdapter,
            R.id.recentRecyclerView to recentAdapter
        ).forEach { (recyclerId, feedAdapter) ->
            findViewById<RecyclerView>(recyclerId).apply {
                layoutManager = LinearLayoutManager(this@MainActivity, LinearLayoutManager.HORIZONTAL, false)
                adapter = feedAdapter
            }
        }
    }

    private fun setupNavigationAndActions() {
        homeRefresh.setOnRefreshListener { loadListingData(showSpinner = false) }
        findViewById<Button>(R.id.homeRetry).setOnClickListener { loadListingData() }
        findViewById<Button>(R.id.homeEmptyAction).setOnClickListener {
            if (allMasterListings.isEmpty()) loadListingData() else clearFilters()
        }

        findViewById<TextView>(R.id.featuredSeeAll).setOnClickListener { openBrowse() }
        findViewById<TextView>(R.id.recentSeeAll).setOnClickListener { openBrowse() }
        findViewById<MaterialCardView>(R.id.browseCard).setOnClickListener { openBrowse() }
        findViewById<MaterialCardView>(R.id.postCard).setOnClickListener {
            startActivity(Intent(this, PostListingActivity::class.java))
        }

        // Re-tapping the Home tab resets filters and scrolls back to the top.
        wireTabBar(R.id.bottomNavBar, NavTab.HOME, onReselect = {
            clearFilters()
            mainScroll.smoothScrollTo(0, 0)
        })
    }

    private fun setupLiveSearch() {
        val clear = findViewById<ImageButton>(R.id.searchClear)
        val voice = findViewById<ImageButton>(R.id.searchVoice)

        // Filtering is local, so it can run on every keystroke without network cost.
        searchBar.addTextChangedListener { text ->
            currentSearchQuery = text?.toString()?.trim().orEmpty()
            clear.isVisible = currentSearchQuery.isNotEmpty()
            voice.isVisible = currentSearchQuery.isEmpty()
            applyFilters()
        }

        voice.setOnClickListener { startVoiceSearchWithPermission() }
        clear.setOnClickListener { searchBar.setText("") }

        // The keyboard's Search key just dismisses the IME and focus; results are already
        // up to date from the text watcher, so there is nothing extra to submit.
        searchBar.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                WindowCompat.getInsetsController(window, searchBar).hide(WindowInsetsCompat.Type.ime())
                searchBar.clearFocus()
                true
            } else {
                false
            }
        }
    }

    private fun startVoiceSearchWithPermission() {
        if (PermissionHelper.hasAll(this, Manifest.permission.RECORD_AUDIO)) {
            launchVoiceSearch()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun launchVoiceSearch() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Listening...")
        }
        // resolveActivity guards devices with no speech recognizer installed; launching
        // anyway would crash with ActivityNotFoundException.
        if (intent.resolveActivity(packageManager) != null) {
            voiceSearchLauncher.launch(intent)
        } else {
            Toast.makeText(this, "Speech recognition is not available.", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Recomputes both carousels from the master list. "All" bypasses the category test;
     * search matches title or description case-insensitively. Featured keeps only listings
     * flagged featured, Recent is everything sorted newest first, and an empty section is
     * hidden entirely rather than shown as a blank strip.
     */
    private fun applyFilters() {
        // Nothing to filter until the first Firestore load completes.
        if (!listingsLoaded) return

        val filtered = allMasterListings.filter { listing ->
            val matchesCategory = currentCategory == "All" ||
                    listing.category.equals(currentCategory, ignoreCase = true)
            val matchesSearch = currentSearchQuery.isEmpty() ||
                    listing.title.contains(currentSearchQuery, ignoreCase = true) ||
                    listing.description.contains(currentSearchQuery, ignoreCase = true)
            matchesCategory && matchesSearch
        }

        val featured = filtered.filter { it.featured }
        val recent = filtered.sortedByDescending { it.createdAt }

        featuredAdapter.updateList(featured)
        recentAdapter.updateList(recent)
        featuredSection.isVisible = featured.isNotEmpty()
        recentSection.isVisible = recent.isNotEmpty()

        updateEmptyState(noListings = allMasterListings.isEmpty(), noMatches = filtered.isEmpty())
    }

    private fun updateEmptyState(noListings: Boolean, noMatches: Boolean) {
        // Two different empties: an empty marketplace offers Refresh, while filters that
        // match nothing offer Clear filters, so the action always fits the cause.
        homeEmptyState.isVisible = noListings || noMatches
        if (!homeEmptyState.isVisible) return

        val title = findViewById<TextView>(R.id.homeEmptyTitle)
        val hint = findViewById<TextView>(R.id.homeEmptyHint)
        val action = findViewById<Button>(R.id.homeEmptyAction)
        if (noListings) {
            title.setText(R.string.home_empty_title)
            hint.setText(R.string.home_empty_hint)
            action.setText(R.string.home_refresh)
        } else {
            title.setText(R.string.home_no_matches_title)
            hint.setText(R.string.home_no_matches_hint)
            action.setText(R.string.clear_filters)
        }
    }

    private fun clearFilters() {
        currentCategory = "All"
        categoryAdapter.setSelected(0)
        searchBar.setText("")
        currentSearchQuery = ""
        applyFilters()
    }

    private fun applySavedLocally(listingId: String, saved: Boolean) {
        // Optimistic heart update; SaveToggle writes to Firestore and rolls back on failure.
        if (saved) userSavedIds.add(listingId) else userSavedIds.remove(listingId)
        syncSavedIds()
    }

    private fun syncSavedIds() {
        featuredAdapter.updateSavedIds(userSavedIds)
        recentAdapter.updateSavedIds(userSavedIds)
    }

    private fun openBrowse() {
        // Carry the active search/category over so Browse opens on the same subset
        // instead of resetting to everything.
        val intent = Intent(this, BrowseActivity::class.java).apply {
            if (currentSearchQuery.isNotEmpty()) putExtra("query", currentSearchQuery)
            if (currentCategory != "All") putExtra("category", currentCategory)
        }
        startActivity(intent)
    }

    private fun restoreState(state: Bundle?) {
        if (state == null) return
        // Only accept a category that still exists in the catalog; a renamed category
        // from an older session must not leave the chip row in a broken state.
        state.getString(STATE_CATEGORY)?.let { category ->
            val index = CategoryCatalog.homeRow().indexOfFirst { it.name == category }
            if (index >= 0) {
                currentCategory = category
                categoryAdapter.setSelected(index)
            }
        }
        // setText fires the text watcher, which repopulates currentSearchQuery for us.
        state.getString(STATE_QUERY)?.let { searchBar.setText(it) }
        pendingScrollY = state.getInt(STATE_SCROLL_Y, 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_CATEGORY, currentCategory)
        outState.putString(STATE_QUERY, currentSearchQuery)
        outState.putInt(STATE_SCROLL_Y, pendingScrollY ?: mainScroll.scrollY)
        super.onSaveInstanceState(outState)
    }

    /**
     * Loads the full public listing set. [showSpinner] is false for silent refreshes
     * (pull-to-refresh, onResume, returning from item detail) so existing content does not
     * flash away while the new data arrives.
     */
    private fun loadListingData(showSpinner: Boolean = true) {
        homeErrorState.isVisible = false
        if (showSpinner) {
            homeLoading.isVisible = true
            hideContentSections()
        }
        ListingRepo.loadPublicListings(
            onSuccess = { listings ->
                if (isDestroyed || isFinishing) return@loadPublicListings
                allMasterListings = listings
                listingsLoaded = true
                homeLoading.isVisible = false
                homeRefresh.isRefreshing = false
                applyFilters()
                // Scroll can only be restored after the carousels have been measured,
                // so defer it to the next layout pass.
                pendingScrollY?.let { scrollY ->
                    mainScroll.doOnNextLayout { mainScroll.scrollTo(0, scrollY) }
                    mainScroll.requestLayout()
                    pendingScrollY = null
                }
            },
            onError = {
                if (isDestroyed || isFinishing) return@loadPublicListings
                listingsLoaded = false
                homeLoading.isVisible = false
                homeRefresh.isRefreshing = false
                hideContentSections()
                homeErrorState.isVisible = true
            }
        )
    }

    private fun hideContentSections() {
        homeEmptyState.isVisible = false
        featuredSection.isVisible = false
        recentSection.isVisible = false
    }

    override fun onResume() {
        super.onResume()
        // Silent refresh once data exists, so posts or saves made elsewhere show up.
        if (listingsLoaded) loadListingData(showSpinner = false)
    }

    override fun onStart() {
        super.onStart()
        // Gate every start on account access (signed in, verified, not expired);
        // checkAccessOnStart redirects to Login when the account no longer qualifies.
        accessJob?.cancel()
        accessJob = checkAccessOnStart {
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return@checkAccessOnStart
            // Make sure a seller profile document exists before the user can post.
            ListingRepo.ensureSellerProfile(uid)
            ListingRepo.getSavedItemIds(uid) { savedList ->
                if (isDestroyed || isFinishing) return@getSavedItemIds
                userSavedIds = savedList.toMutableSet()
                syncSavedIds()
            }
        }
    }

    override fun onStop() {
        accessJob?.cancel()
        super.onStop()
    }

    companion object {
        // Keys for the transient UI state kept across configuration changes.
        private const val STATE_CATEGORY = "home.category"
        private const val STATE_QUERY = "home.query"
        private const val STATE_SCROLL_Y = "home.scrollY"
    }
}