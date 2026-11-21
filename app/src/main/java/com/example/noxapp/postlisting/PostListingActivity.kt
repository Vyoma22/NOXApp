// Handles listing creation and editing, including media uploads and pickup location selection.

package com.example.noxapp.postlisting

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.example.noxapp.R
import com.example.noxapp.core.NavTab
import com.example.noxapp.core.PermissionHelper
import com.example.noxapp.core.applyEdgeToEdgeInsets
import com.example.noxapp.core.dp
import com.example.noxapp.core.wireTabBar
import com.example.noxapp.listing.data.CampusLocations
import com.example.noxapp.listing.data.CategoryCatalog
import com.example.noxapp.listing.data.Listing
import com.example.noxapp.listing.data.ListingRepo
import com.example.noxapp.listing.media.MediaHelper
import com.example.noxapp.listing.data.formatPrice
import com.example.noxapp.map.MapActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.storage.FirebaseStorage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * The post form, serving both create and edit: a non-blank [EXTRA_LISTING_ID] extra switches it
 * into edit mode, prefilling the fields and keeping the media already in Storage. Picked photos
 * and videos stay as local Uris until submit, when they are uploaded to Firebase Storage in
 * parallel and their download URLs are written into the Firestore listing document.
 */
class PostListingActivity : AppCompatActivity() {

    // Newly picked local media (gallery or camera); nothing is uploaded until submit succeeds.
    private val pickedMedia: MutableList<Uri> = mutableListOf()
    // Download URLs of media already in Storage, kept when editing so untouched files are not
    // re-uploaded on save.
    private val existingMediaUrls: MutableList<String> = mutableListOf()
    private val storage = FirebaseStorage.getInstance()

    private lateinit var itmName: EditText
    private lateinit var itmCategory: Spinner
    private lateinit var itmPrice: EditText
    private lateinit var itmConditions: RadioGroup
    private lateinit var itmDesc: EditText
    private lateinit var listingLocation: Spinner
    private lateinit var postListingButton: Button
    private lateinit var mediaPreviewLabel: TextView
    private lateinit var mediaPreviewScroll: HorizontalScrollView
    private lateinit var mediaPreviewRow: LinearLayout
    private lateinit var formScrollView: ScrollView
    private lateinit var postErrorMedia: TextView
    private lateinit var postErrorTitle: TextView
    private lateinit var postErrorPrice: TextView
    private lateinit var postErrorDescription: TextView

    private var validationAttempted = false
    private var cameraTempUri: Uri? = null
    private var pendingCameraIsVideo = false
    private var editingListing: Listing? = null
    // The map pin and its address label are one selection: coordinates and label are set
    // together from the map result and cleared together when a building is chosen, so the
    // stored label can never disagree with the stored coordinates.
    private var pickedLat: Double? = null
    private var pickedLng: Double? = null
    private var pickedLabel: String? = null
    // True while a programmatic setSelection runs, so the spinner listener does not treat it
    // as a user choice and wipe the pin we just restored.
    private var suppressLocationClear = false

    // Spinner entries: every campus building plus one trailing custom/pinned entry, whose index
    // is exactly the building count (the convention PickupLocationSelection relies on).
    private val locationOptions = mutableListOf<String>()
    private var customLocationIndex = 0
    // Where to revert the spinner if the user backs out of the map without picking a pin.
    private var previousBuildingIndex = 0
    // Non-null only while the map picker is open for a not-yet-picked custom location.
    private var pendingCustomPickRevertIndex: Int? = null

    // Caps enforced in both the gallery picker and the camera result: 5 media items per listing,
    // videos at most 5 seconds so uploads stay small on campus Wi-Fi or mobile data.
    private val maxMedia = 5
    private val maxVideoSeconds = 5

    // Video capture needs RECORD_AUDIO on top of CAMERA. A permanent denial cannot be re-prompted
    // by Android, so the dialog points to Settings instead of asking again.
    private val requestCameraPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (results.values.all { it }) {
                launchCamera(pendingCameraIsVideo)
            } else {
                val permissions = cameraPermissionsFor(pendingCameraIsVideo)
                val permanent = PermissionHelper.isPermanentlyDenied(this, permissions)
                PermissionHelper.showDeniedDialog(
                    activity = this,
                    title = if (pendingCameraIsVideo) "Camera & Microphone Needed" else "Camera Permission Needed",
                    message = when {
                        pendingCameraIsVideo && permanent ->
                            "Camera or microphone access was disabled. Enable both in Settings to record a listing video, or pick a video from your gallery."
                        pendingCameraIsVideo ->
                            "NOX needs both camera and microphone access to record videos with audio for your listing."
                        permanent ->
                            "Camera access was disabled. Enable it in Settings to take item photos, or choose photos from your gallery instead."
                        else ->
                            "NOX needs camera access to take photos of your listing. You can still upload existing photos from your gallery."
                    },
                    permanentlyDenied = permanent,
                    onRetry = { checkAndLaunchCamera(pendingCameraIsVideo) }
                )
            }
        }

    // The picker's limit (5) is per pick, not per listing, so re-check the remaining slots and
    // trim. The system picker cannot enforce video duration, so over-long videos are rejected
    // here with a toast.
    private val pickMultipleMedia =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(5)) { uris ->
            if (uris.isEmpty()) return@registerForActivityResult

            val availableSlots = maxMedia - mediaCount()
            if (availableSlots <= 0) {
                Toast.makeText(this, R.string.post_max_media, Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }

            val validUris = uris.filter { uri ->
                if (isVideoUri(uri) && !isVideoWithinLimit(uri)) {
                    Toast.makeText(this, "Videos must be $maxVideoSeconds seconds or less", Toast.LENGTH_SHORT).show()
                    false
                } else {
                    true
                }
            }.take(availableSlots)

            if (validUris.isNotEmpty()) {
                pickedMedia.addAll(validUris)
                refreshMediaUi()
                Toast.makeText(
                    this,
                    getString(R.string.post_media_added, validUris.size, mediaCount()),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

    private val takePhotoLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture(), ::onCameraMediaCaptured)

    private val takeVideoLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            onCameraMediaCaptured(result.resultCode == RESULT_OK)
        }

    private val mapPickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            // A cancelled pick must not leave the spinner on the custom entry with no pin,
            // so revert to the building that was selected before the map opened.
            if (result.resultCode != RESULT_OK || data == null ||
                !data.getBooleanExtra(MapActivity.EXTRA_HAS_SELECTION, false)
            ) {
                revertPendingCustomPick()
                return@registerForActivityResult
            }

            // Coordinates and label arrive together and are stored together; when the map has
            // no address for the pin, the label defaults to "Pinned location".
            pickedLat = data.getDoubleExtra(MapActivity.EXTRA_CENTER_LAT, 0.0)
            pickedLng = data.getDoubleExtra(MapActivity.EXTRA_CENTER_LNG, 0.0)
            pickedLabel = data.getStringExtra(MapActivity.EXTRA_LOCATION_LABEL)
                ?: getString(R.string.post_location_pinned)
            pendingCustomPickRevertIndex = null
            selectCustomLocationEntry()
            renderPickedLocation()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_post_listing)
        applyEdgeToEdgeInsets(R.id.rootContainer, R.id.bottomNavBar)

        itmName = findViewById(R.id.etItmName)
        itmCategory = findViewById(R.id.spiCategory)
        itmPrice = findViewById(R.id.etPrice)
        itmConditions = findViewById(R.id.radgroupCondition)
        itmDesc = findViewById(R.id.etDescription)
        listingLocation = findViewById(R.id.spiLocation)
        postListingButton = findViewById(R.id.btnPostList)
        mediaPreviewLabel = findViewById(R.id.mediaPreviewLabel)
        mediaPreviewScroll = findViewById(R.id.mediaPreviewScroll)
        mediaPreviewRow = findViewById(R.id.mediaPreviewRow)
        formScrollView = findViewById(R.id.formScrollView)
        postErrorMedia = findViewById(R.id.postErrorMedia)
        postErrorTitle = findViewById(R.id.postErrorTitle)
        postErrorPrice = findViewById(R.id.postErrorPrice)
        postErrorDescription = findViewById(R.id.postErrorDescription)
        refreshMediaUi()

        setupSpinners()
        setupMediaPicker()
        setupMapPicker()
        setupInsetScrolling()
        setupBottomNavigation()

        findViewById<ImageButton>(R.id.backBtn).setOnClickListener { finish() }
        postListingButton.setOnClickListener { submitListing() }
        watchForFixes(itmName)
        watchForFixes(itmPrice)
        watchForFixes(itmDesc)

        restoreDraft(savedInstanceState)

        // Edit mode is driven purely by the extra. On rotation (savedInstanceState != null) the
        // draft already holds the form values, so only the listing metadata is reloaded, not
        // the fields, and the user's unsaved edits survive.
        intent.getStringExtra(EXTRA_LISTING_ID)?.takeIf { it.isNotBlank() }
            ?.let { loadListingForEdit(it, restoreForm = savedInstanceState == null) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // Uris and URLs are not view state, so save them as strings; the EditTexts and spinners
        // restore their own values through Android's view hierarchy state.
        outState.putStringArrayList(STATE_PICKED_IMAGES, ArrayList(pickedMedia.map { it.toString() }))
        outState.putStringArrayList(STATE_EXISTING_IMAGES, ArrayList(existingMediaUrls))
        cameraTempUri?.let { outState.putString(STATE_CAMERA_URI, it.toString()) }
        outState.putBoolean(STATE_PENDING_CAMERA_VIDEO, pendingCameraIsVideo)
        pickedLat?.let { outState.putDouble(STATE_PICK_LAT, it) }
        pickedLng?.let { outState.putDouble(STATE_PICK_LNG, it) }
        outState.putString(STATE_PICK_LABEL, pickedLabel)
        outState.putInt(STATE_PREVIOUS_BUILDING, previousBuildingIndex)
        pendingCustomPickRevertIndex?.let { outState.putInt(STATE_PENDING_REVERT, it) }
        outState.putBoolean(STATE_VALIDATION_ATTEMPTED, validationAttempted)
        super.onSaveInstanceState(outState)
    }

    private fun restoreDraft(state: Bundle?) {
        if (state == null) return
        state.getStringArrayList(STATE_PICKED_IMAGES)?.forEach { pickedMedia.add(Uri.parse(it)) }
        state.getStringArrayList(STATE_EXISTING_IMAGES)?.let { existingMediaUrls.addAll(it) }
        cameraTempUri = state.getString(STATE_CAMERA_URI)?.let { Uri.parse(it) }
        pendingCameraIsVideo = state.getBoolean(STATE_PENDING_CAMERA_VIDEO, false)
        // containsKey distinguishes "no pin" from a stored 0.0: getDouble returns 0.0 for a
        // missing key, which would otherwise fabricate a pin at null island.
        if (state.containsKey(STATE_PICK_LAT)) pickedLat = state.getDouble(STATE_PICK_LAT)
        if (state.containsKey(STATE_PICK_LNG)) pickedLng = state.getDouble(STATE_PICK_LNG)
        pickedLabel = state.getString(STATE_PICK_LABEL)
        previousBuildingIndex = state.getInt(STATE_PREVIOUS_BUILDING, 0)
        if (state.containsKey(STATE_PENDING_REVERT)) {
            pendingCustomPickRevertIndex = state.getInt(STATE_PENDING_REVERT)
        }
        validationAttempted = state.getBoolean(STATE_VALIDATION_ATTEMPTED, false)
        refreshMediaUi()
        renderPickedLocation()
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        // Re-show inline errors after rotation only if the user already tried to submit;
        // a fresh form must never open covered in errors.
        if (validationAttempted) {
            renderInlineErrors(PostListingValidator.validate(currentInput()))
        }
    }

    private fun setupSpinners() {
        val categoryAdapter = ArrayAdapter(this, R.layout.item_spinner, CategoryCatalog.NAMES)
        categoryAdapter.setDropDownViewResource(R.layout.item_spinner_dropdown)
        itmCategory.adapter = categoryAdapter

        locationOptions.clear()
        locationOptions.addAll(resources.getStringArray(R.array.locations))
        customLocationIndex = locationOptions.size
        locationOptions.add(getString(R.string.post_location_custom_option))

        val locationAdapter = ArrayAdapter(this, R.layout.item_spinner, locationOptions)
        locationAdapter.setDropDownViewResource(R.layout.item_spinner_dropdown)
        listingLocation.adapter = locationAdapter
        listingLocation.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                // Ignore programmatic selections (edit-mode prefill, revert after a cancelled
                // map pick); only real user choices may change or clear the pin.
                if (suppressLocationClear) return
                if (PickupLocationSelection.isCustom(position, customLocationIndex)) {
                    onCustomLocationSelected()
                } else {
                    // Choosing a building discards any map pin so the stored label and
                    // coordinates never disagree.
                    previousBuildingIndex = position
                    clearPickedLocation()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun setupMediaPicker() {
        findViewById<View>(R.id.btnAddImage).setOnClickListener {
            if (mediaCount() >= maxMedia) {
                Toast.makeText(this, R.string.post_max_media, Toast.LENGTH_SHORT).show()
            } else {
                showMediaSourceDialog()
            }
        }
    }

    private fun setupMapPicker() {
        findViewById<MaterialButton>(R.id.btnPickOnMap).setOnClickListener { launchMapPicker() }
    }

    private fun launchMapPicker() {
        // Reopen the map on the existing pin, or on the campus center for a first pick.
        val lat = pickedLat ?: CampusLocations.ONTARIO_TECH.first
        val lng = pickedLng ?: CampusLocations.ONTARIO_TECH.second
        mapPickerLauncher.launch(
            Intent(this, MapActivity::class.java)
                .putExtra(MapActivity.EXTRA_PICK_LOCATION, true)
                .putExtra(MapActivity.EXTRA_CENTER_LAT, lat)
                .putExtra(MapActivity.EXTRA_CENTER_LNG, lng)
        )
    }

    private fun setupInsetScrolling() {
        // With edge-to-edge the window must not resize for the keyboard (pre-R behavior), so
        // opt out on R+ and pad the scroll view manually instead.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        }
        val scroll = findViewById<ScrollView>(R.id.formScrollView)
        val tabBar = findViewById<View>(R.id.bottomNavBar)
        val base = scroll.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            // Add only the keyboard height not already covered by the tab bar, so the focused
            // field can be scrolled above the IME without double-counting the bar.
            val covered =
                (insets.getInsets(WindowInsetsCompat.Type.ime()).bottom - tabBar.height)
                    .coerceAtLeast(0)
            view.updatePadding(bottom = base + covered)
            insets
        }
    }

    private fun setupBottomNavigation() {
        wireTabBar(R.id.bottomNavBar, NavTab.POST, onReselect = {
            formScrollView.smoothScrollTo(0, 0)
        })
    }

    private fun showMediaSourceDialog() {
        val options = arrayOf("Take Photo", "Record Video (Max ${maxVideoSeconds}s)", "Choose from Gallery")
        AlertDialog.Builder(this)
            .setTitle("Add Media")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> checkAndLaunchCamera(isVideo = false)
                    1 -> checkAndLaunchCamera(isVideo = true)
                    2 -> pickMultipleMedia.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                    )
                }
            }
            .show()
    }

    private fun cameraPermissionsFor(isVideo: Boolean): Array<String> =
        if (isVideo) arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        else arrayOf(Manifest.permission.CAMERA)

    private fun checkAndLaunchCamera(isVideo: Boolean) {
        pendingCameraIsVideo = isVideo
        val required = cameraPermissionsFor(isVideo)
        if (PermissionHelper.hasAll(this, *required)) {
            launchCamera(isVideo)
        } else {
            requestCameraPermissionsLauncher.launch(required)
        }
    }

    private fun launchCamera(isVideo: Boolean) {
        // The camera app writes into our cache file through a FileProvider content Uri; handing
        // out a raw file:// Uri would throw FileUriExposedException on modern Android. The Uri
        // is remembered so the result callback knows where the capture landed, even after the
        // process is recreated while the camera app is in front.
        val directory = externalCacheDir ?: cacheDir
        val ext = if (isVideo) ".mp4" else ".jpg"
        val tempFile = File.createTempFile("captured_media_", ext, directory)
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", tempFile)

        cameraTempUri = uri
        runCatching {
            if (isVideo) {
                // Quality 0 (low) keeps the file small; the duration limit is only a hint to
                // the camera app, so the result is re-checked in onCameraMediaCaptured.
                val videoIntent = Intent(MediaStore.ACTION_VIDEO_CAPTURE).apply {
                    putExtra(MediaStore.EXTRA_OUTPUT, uri)
                    putExtra(MediaStore.EXTRA_DURATION_LIMIT, maxVideoSeconds)
                    putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 0)
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                takeVideoLauncher.launch(videoIntent)
            } else {
                takePhotoLauncher.launch(uri)
            }
        }.onFailure {
            // Some devices have no app that handles the capture intent; fail with a toast
            // instead of an ActivityNotFoundException crash.
            Log.e("PostListingActivity", "No camera app available", it)
            Toast.makeText(this, R.string.post_camera_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun onCameraMediaCaptured(success: Boolean) {
        val uri = cameraTempUri ?: return
        if (!success) return

        // Re-check the caps defensively: the duration limit extra is only a hint, so the
        // camera app may have recorded longer than requested.
        if (mediaCount() >= maxMedia) {
            Toast.makeText(this, R.string.post_max_media, Toast.LENGTH_SHORT).show()
            return
        }

        if (isVideoUri(uri) && !isVideoWithinLimit(uri)) {
            Toast.makeText(this, "Video must be $maxVideoSeconds seconds or less", Toast.LENGTH_SHORT).show()
            return
        }

        pickedMedia.add(uri)
        refreshMediaUi()
        Toast.makeText(this, getString(R.string.post_photo_added, mediaCount()), Toast.LENGTH_SHORT).show()
    }

    private fun loadListingForEdit(listingId: String, restoreForm: Boolean) {
        ListingRepo.getListing(listingId) { listing ->
            if (isDestroyed) return@getListing
            if (listing == null) {
                Toast.makeText(this, R.string.post_edit_missing, Toast.LENGTH_LONG).show()
                finish()
                return@getListing
            }

            editingListing = listing
            findViewById<TextView>(R.id.headerTitle).setText(R.string.post_edit_title)
            postListingButton.setText(R.string.post_save_changes)

            // On rotation the draft and view state already hold the user's edits; only the
            // metadata above is refreshed, never the fields below.
            if (!restoreForm) return@getListing

            existingMediaUrls.clear()
            existingMediaUrls.addAll(listing.imageUrls)

            itmName.setText(listing.title)
            itmPrice.setText(formatPrice(listing.price))
            itmDesc.setText(listing.description)
            itmCategory.setSelection(
                CategoryCatalog.NAMES.indexOfFirst { it.equals(listing.category, ignoreCase = true) }
                    .coerceAtLeast(0)
            )

            val buildings = resources.getStringArray(R.array.locations).toList()
            val locationIndex = PickupLocationSelection.selectionFor(listing.pickupLocation, buildings)
            if (PickupLocationSelection.isCustom(locationIndex, customLocationIndex)) {
                // Restore label and coordinates as a pair. 0,0 means "no pin" in the data model
                // (older listings may carry a custom label without coordinates).
                pickedLabel = listing.pickupLocation.ifBlank { getString(R.string.post_location_pinned) }
                if (listing.latitude != 0.0 || listing.longitude != 0.0) {
                    pickedLat = listing.latitude
                    pickedLng = listing.longitude
                }
            } else {
                previousBuildingIndex = locationIndex
            }
            // Prefill the spinner without letting the listener clear the pin just restored.
            withSuppressedLocationClear { listingLocation.setSelection(locationIndex) }

            itmConditions.check(
                when (listing.condition.lowercase(Locale.getDefault())) {
                    "new" -> R.id.radBtnNew
                    "like new" -> R.id.radBtnLikeNew
                    else -> R.id.radBtnUsed
                }
            )

            refreshMediaUi()
            renderPickedLocation()
        }
    }

    private fun submitListing() {
        val input = currentInput()
        val errors = PostListingValidator.validate(input)
        if (errors.isNotEmpty()) {
            // Show every error at once and jump to the first; the flag turns on live
            // re-validation so errors clear as the user fixes each field.
            validationAttempted = true
            renderInlineErrors(errors)
            focusFirstInvalid(errors)
            return
        }

        // The custom spinner entry is meaningless without an actual map pin behind it.
        val customLocationSelected = PickupLocationSelection.isCustom(
            listingLocation.selectedItemPosition,
            customLocationIndex
        )
        if (customLocationSelected && !hasPickedLocation()) {
            Toast.makeText(this, R.string.post_location_pick_required, Toast.LENGTH_LONG).show()
            return
        }

        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (uid == null) {
            Toast.makeText(this, R.string.post_sign_in_required, Toast.LENGTH_LONG).show()
            return
        }

        val price = PostListingValidator.parsePrice(input.priceText) ?: 0.0
        // Prefer the picked address label; a pin without an address falls back to "Pinned
        // location", and a building selection stores the spinner text as-is.
        val location = pickedLabel?.takeIf { it.isNotBlank() }
            ?: if (customLocationSelected) getString(R.string.post_location_pinned)
            else listingLocation.selectedItem?.toString().orEmpty()

        // Disable the button so a second tap cannot start a duplicate upload or listing.
        postListingButton.isEnabled = false
        postListingButton.setText(R.string.post_uploading)

        // Denormalize the seller's display name onto the listing so grids can render it
        // without an extra profile read per card.
        ListingRepo.getUserProfile(uid) { profile ->
            val displayName = profile?.displayName ?: "Student"

            lifecycleScope.launch {
                try {
                    // Upload all picked files in parallel; coroutineScope cancels the sibling
                    // uploads if any one of them throws.
                    val uploadedUrls = coroutineScope {
                        pickedMedia.map { uri -> async { uploadMediaFile(uri) } }.awaitAll()
                    }
                    // Kept media first, new uploads after, so the cover image stays stable
                    // across edits unless the user removed it.
                    val allMedia = existingMediaUrls + uploadedUrls
                    // Editing copies the existing document (preserving id, seller and signals);
                    // creating starts a fresh Listing owned by the signed-in student.
                    val base = editingListing ?: Listing(sellerId = uid, sellerName = displayName)
                    val updatedListing = base.copy(
                        title = input.title.trim(),
                        category = input.category,
                        price = price,
                        description = input.description.trim(),
                        pickupLocation = location,
                        condition = input.condition,
                        imageUrls = allMedia,
                        // 0.0 doubles as "no pin" for building-based pickups.
                        latitude = pickedLat ?: 0.0,
                        longitude = pickedLng ?: 0.0,
                        // Remember the old price only when an edit actually changes it, so the
                        // detail sheet can show a price drop; other edits keep the earlier value.
                        previousPrice = if (editingListing != null && price != base.price) {
                            base.price
                        } else {
                            base.previousPrice
                        }
                    )

                    if (editingListing != null) {
                        ListingRepo.updateListing(updatedListing)
                        Toast.makeText(this@PostListingActivity, R.string.post_updated, Toast.LENGTH_SHORT).show()
                    } else {
                        val newListingId = ListingRepo.createListing(updatedListing)
                        Log.d("PostListingActivity", "Listing written to Firestore: $newListingId")
                        Toast.makeText(this@PostListingActivity, R.string.post_success, Toast.LENGTH_SHORT).show()
                    }

                    // RESULT_OK tells the screen that opened the form to refresh its listings.
                    setResult(RESULT_OK)
                    finish()
                } catch (e: Exception) {
                    Log.e("PostListingActivity", "Failed to complete listing submission", e)
                    Toast.makeText(
                        this@PostListingActivity,
                        getString(R.string.post_upload_error, e.message.orEmpty()),
                        Toast.LENGTH_LONG
                    ).show()
                    // Re-enable the button so the user can retry without losing the form.
                    postListingButton.isEnabled = true
                    postListingButton.setText(
                        if (editingListing != null) R.string.post_save_changes else R.string.post_submit
                    )
                }
            }
        }
    }

    private suspend fun uploadMediaFile(uri: Uri): String {
        // Random names mean re-posting the same photo never collides with an earlier upload.
        val fileId = UUID.randomUUID().toString()
        val isVideo = isVideoUri(uri)

        if (isVideo) {
            // Videos get a companion "<id>_thumb.jpg" (the first frame) uploaded alongside the
            // "<id>.mp4". MediaHelper derives the thumbnail URL from the video URL by that
            // naming convention, so grids show a still image without decoding the video.
            extractFirstFrame(uri)?.let { thumbBitmap ->
                val baos = ByteArrayOutputStream()
                // 70% JPEG quality: the thumb is only ever shown at grid size, so keep it small.
                thumbBitmap.compress(Bitmap.CompressFormat.JPEG, 70, baos)
                storage.reference.child("listings/${fileId}_thumb.jpg")
                    .putBytes(baos.toByteArray())
                    .await()
            }
        }

        val ext = if (isVideo) "mp4" else "jpg"
        val ref = storage.reference.child("listings/$fileId.$ext")
        val stream = contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Could not open selected file")
        // Stream the file instead of buffering it whole; await() suspends until Storage finishes
        // and throws on failure, which the submit catch block turns into a retryable toast.
        stream.use { input -> ref.putStream(input).await() }
        return ref.downloadUrl.await().toString()
    }

    // A video with no usable frame still uploads; it just gets no companion thumbnail.
    private fun extractFirstFrame(uri: Uri): Bitmap? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(this, uri)
            // OPTION_CLOSEST_SYNC grabs the keyframe nearest time 0: fast and always decodable.
            retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } finally {
            retriever.release()
        }
    }.getOrNull()

    private fun isVideoUri(uri: Uri): Boolean =
        // Camera temp files may report no MIME type, so also fall back to the .mp4 extension.
        contentResolver.getType(uri)?.startsWith("video/") == true ||
                uri.toString().endsWith(".mp4", ignoreCase = true)

    // Unreadable metadata is treated as too long rather than risking a huge upload.
    private fun isVideoWithinLimit(uri: Uri): Boolean = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(this, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            // +500ms tolerance: camera apps routinely overshoot the requested duration limit
            // by a fraction of a second.
            durationMs <= (maxVideoSeconds * 1000L) + 500L
        } finally {
            retriever.release()
        }
    }.getOrDefault(false)

    private fun currentInput() = PostListingValidator.Input(
        hasMedia = mediaCount() > 0,
        title = itmName.text.toString(),
        priceText = itmPrice.text.toString(),
        description = itmDesc.text.toString(),
        category = itmCategory.selectedItem?.toString().orEmpty(),
        condition = selectedCondition()
    )

    private fun selectedCondition(): String {
        val checkedId = itmConditions.checkedRadioButtonId
        return if (checkedId == -1) "" else findViewById<RadioButton>(checkedId).text.toString()
    }

    private fun renderInlineErrors(
        errors: Map<PostListingValidator.Field, PostListingValidator.Error>
    ) {
        renderInlineError(postErrorMedia, errors[PostListingValidator.Field.MEDIA], R.string.post_error_media)
        renderInlineError(postErrorTitle, errors[PostListingValidator.Field.TITLE], R.string.post_error_title)
        renderInlineError(postErrorPrice, errors[PostListingValidator.Field.PRICE], R.string.post_error_price)
        renderInlineError(postErrorDescription, errors[PostListingValidator.Field.DESCRIPTION], R.string.post_error_description)
    }

    private fun renderInlineError(view: TextView, error: PostListingValidator.Error?, messageRes: Int) {
        view.isVisible = error != null
        if (error != null) view.setText(messageRes)
    }

    private fun focusFirstInvalid(errors: Map<PostListingValidator.Field, PostListingValidator.Error>) {
        val field = PostListingValidator.Field.entries.firstOrNull { it in errors } ?: return
        val target: View = when (field) {
            PostListingValidator.Field.MEDIA -> findViewById(R.id.btnAddImage)
            PostListingValidator.Field.TITLE -> itmName
            PostListingValidator.Field.CATEGORY -> itmCategory
            PostListingValidator.Field.PRICE -> itmPrice
            PostListingValidator.Field.CONDITION -> itmConditions
            PostListingValidator.Field.DESCRIPTION -> itmDesc
        }
        if (target is EditText) target.requestFocus()
        scrollIntoView(target)
    }

    private fun scrollIntoView(view: View) {
        val rect = Rect()
        view.getDrawingRect(rect)
        formScrollView.offsetDescendantRectToMyCoords(view, rect)
        val top = formScrollView.scrollY + rect.top - dp(16)
        formScrollView.smoothScrollTo(0, top.coerceAtLeast(0))
    }

    private fun watchForFixes(editText: EditText) {
        // Re-validate on typing only after the first submit attempt: errors appear on submit
        // and clear as the user fixes them, never while they are first filling the form.
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (validationAttempted) {
                    renderInlineErrors(PostListingValidator.validate(currentInput()))
                }
            }
        })
    }

    private fun mediaCount() = existingMediaUrls.size + pickedMedia.size

    private fun updateMediaSubtitle() {
        findViewById<TextView>(R.id.btnText2)?.text =
            getString(R.string.post_media_count, mediaCount())
    }

    private fun refreshMediaUi() {
        updateMediaSubtitle()
        renderMediaPreviews()
        refreshMediaError()
    }

    private fun refreshMediaError() {
        if (!validationAttempted) return
        val error = if (mediaCount() == 0) PostListingValidator.Error.MEDIA_REQUIRED else null
        renderInlineError(postErrorMedia, error, R.string.post_error_media)
    }

    private fun renderMediaPreviews() {
        val count = mediaCount()
        val hasMedia = count > 0

        mediaPreviewLabel.isVisible = hasMedia
        mediaPreviewScroll.isVisible = hasMedia
        mediaPreviewRow.removeAllViews()
        if (!hasMedia) return

        mediaPreviewLabel.text = getString(R.string.post_selected_media, count)
        // Iterate snapshots: the remove callbacks mutate the backing lists, and kept media
        // renders before new picks to match the upload order used on submit.
        existingMediaUrls.toList().forEach { url ->
            mediaPreviewRow.addView(mediaPreview(url, MediaHelper.isVideoUrl(url)) {
                existingMediaUrls.remove(url)
                refreshMediaUi()
            })
        }
        pickedMedia.toList().forEach { uri ->
            mediaPreviewRow.addView(mediaPreview(uri, isVideoUri(uri)) {
                pickedMedia.remove(uri)
                refreshMediaUi()
            })
        }
    }

    private fun mediaPreview(model: Any, isVideo: Boolean, onRemove: () -> Unit): View {
        val size = dp(84)
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = dp(10) }
            radius = dp(12).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            // MaterialCardView animates elevation on press by default; disable it so the flat
            // preview tiles do not jump inside the horizontal row.
            stateListAnimator = null
            setCardBackgroundColor(ContextCompat.getColor(this@PostListingActivity, R.color.nox_field_bg))
        }
        val frame = FrameLayout(this)
        val image = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = getString(R.string.post_selected_media_item)
        }

        MediaHelper.loadThumbnail(image, model)
        if (isVideo) {
            card.setOnClickListener { MediaHelper.playVideo(this, model) }
        }
        frame.addView(image)

        if (isVideo) {
            frame.addView(ImageView(this).apply {
                setImageResource(android.R.drawable.ic_media_play)
                layoutParams = FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)
                setColorFilter(ContextCompat.getColor(this@PostListingActivity, R.color.white))
            })
        }

        frame.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_close)
            background = ContextCompat.getDrawable(this@PostListingActivity, R.drawable.media_remove_bg)
            layoutParams = FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END)
            minimumWidth = 0
            minimumHeight = 0
            contentDescription = getString(R.string.post_remove_media)
            setPadding(dp(7), dp(7), dp(7), dp(7))
            setColorFilter(ContextCompat.getColor(this@PostListingActivity, R.color.white))
            setOnClickListener { onRemove() }
        })
        card.addView(frame)
        return card
    }

    private fun renderPickedLocation() {
        // The label under the spinner mirrors the pin: show the address plus coordinates when
        // both exist, the label alone otherwise, and hide the row when nothing is picked.
        val label = findViewById<TextView>(R.id.tvPickedLocation)
        val lat = pickedLat
        val lng = pickedLng
        if (pickedLabel.isNullOrBlank() && lat == null) {
            label.isVisible = false
            label.text = ""
        } else {
            val text = pickedLabel?.takeIf { it.isNotBlank() }
                ?: getString(R.string.post_location_pinned)
            label.isVisible = true
            label.text = if (lat != null && lng != null) {
                getString(R.string.post_picked_location_coords, text, lat, lng)
            } else {
                getString(R.string.post_picked_location, text)
            }
        }
    }

    // A pin counts as picked if either a label or a coordinate pair exists.
    private fun hasPickedLocation(): Boolean =
        !pickedLabel.isNullOrBlank() || (pickedLat != null && pickedLng != null)

    private fun onCustomLocationSelected() {
        // Re-selecting custom with an existing pin just re-renders it; with no pin yet, open
        // the map immediately and remember where to revert if the user cancels.
        if (hasPickedLocation()) {
            renderPickedLocation()
            return
        }
        pendingCustomPickRevertIndex = previousBuildingIndex
        launchMapPicker()
    }

    // Runs a programmatic spinner selection without letting the item-selected listener treat
    // it as a user choice (which would clear the pin or reopen the map).
    private inline fun withSuppressedLocationClear(block: () -> Unit) {
        suppressLocationClear = true
        try {
            block()
        } finally {
            suppressLocationClear = false
        }
    }

    private fun selectCustomLocationEntry() {
        withSuppressedLocationClear { listingLocation.setSelection(customLocationIndex) }
    }

    // Called when the map picker returns without a selection: undo the custom entry so the
    // spinner never shows "Custom location" with no pin behind it.
    private fun revertPendingCustomPick() {
        val revertTo = pendingCustomPickRevertIndex ?: return
        pendingCustomPickRevertIndex = null
        withSuppressedLocationClear { listingLocation.setSelection(revertTo) }
    }

    // Label and coordinates are cleared together so they can never disagree (see pickedLat).
    private fun clearPickedLocation() {
        if (pickedLat == null && pickedLng == null && pickedLabel == null) return
        pickedLat = null
        pickedLng = null
        pickedLabel = null
        renderPickedLocation()
    }

    companion object {
        // A non-blank value for this extra switches the form from create into edit mode.
        const val EXTRA_LISTING_ID = "listingId"

        private const val STATE_PICKED_IMAGES = "post.pickedImages"
        private const val STATE_EXISTING_IMAGES = "post.existingImages"
        private const val STATE_CAMERA_URI = "post.cameraUri"
        private const val STATE_PENDING_CAMERA_VIDEO = "post.pendingCameraVideo"
        private const val STATE_PICK_LAT = "post.pickLat"
        private const val STATE_PICK_LNG = "post.pickLng"
        private const val STATE_PICK_LABEL = "post.pickLabel"
        private const val STATE_PREVIOUS_BUILDING = "post.previousBuilding"
        private const val STATE_PENDING_REVERT = "post.pendingRevert"
        private const val STATE_VALIDATION_ATTEMPTED = "post.validationAttempted"
    }
}