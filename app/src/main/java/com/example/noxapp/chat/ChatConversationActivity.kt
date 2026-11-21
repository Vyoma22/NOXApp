// Presents a listing conversation with messaging, sale confirmation, and seller rating controls.

package com.example.noxapp.chat

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.noxapp.R
import com.example.noxapp.chat.adapters.ChatMessage
import com.example.noxapp.chat.adapters.ChatMessageAdapter
import com.example.noxapp.core.checkAccessOnStart
import com.example.noxapp.listing.detail.ItemDetailDialog
import com.example.noxapp.listing.data.Listing
import com.example.noxapp.listing.data.ListingRepo
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.Job
import kotlin.math.max

/**
 * One buyer-seller chat about one listing, plus the sale handshake controls for that listing.
 *
 * Three Firestore listeners run while the screen is started: messages, the sale transaction and
 * the seller rating. All UI state is derived from those snapshots in [renderSaleActions], so the
 * two participants see the same stage of the sale without refreshing. With no listingId and no
 * conversationId in the intent the screen runs in a local preview mode that writes nothing.
 */
class ChatConversationActivity : AppCompatActivity() {

    // Fixed uids used only by preview mode, so the sample bubbles still alternate sides.
    private val previewSellerId = "preview-seller"
    private val previewBuyerId = "preview-buyer"

    private val listingId: String
        get() = intent.getStringExtra("listingId").orEmpty()

    private val conversationId: String
        get() = intent.getStringExtra("conversationId").orEmpty()

    // Neither id present means the screen was opened for a layout preview, not a real chat.
    private val isPreview: Boolean
        get() = listingId.isBlank() && conversationId.isBlank()

    private val currentUserId: String
        get() = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()

    // Sample thread shown in preview mode; never sent anywhere.
    private val messages = mutableListOf(
        ChatMessage(previewBuyerId, "Hi! Is this still available?"),
        ChatMessage(previewSellerId, "Yes it is!"),
        ChatMessage(previewBuyerId, "Great! Can we meet on campus tomorrow?"),
        ChatMessage(previewSellerId, "Sure! I'm free after 2pm near the library."),
        ChatMessage(previewBuyerId, "Perfect, see you then!")
    )

    private lateinit var messageAdapter: ChatMessageAdapter
    private lateinit var messagesRecyclerView: RecyclerView

    // Held so onStop can detach them; a leaked registration keeps reading (and billing) after
    // the screen is gone.
    private var liveMessageListener: ListenerRegistration? = null
    private var saleStatusListener: ListenerRegistration? = null
    private var ratingListener: ListenerRegistration? = null
    private var accessJob: Job? = null

    private var currentListing: Listing? = null
    // Last thumbnail URL handed to Coil, so repeated header renders do not restart the load.
    private var loadedThumbnailUrl: String? = null
    // Latest snapshots; null means "no sale yet" / "not rated yet".
    private var currentSaleTransaction: SaleTransaction? = null
    private var currentRatingRecord: SellerRatingRecord? = null
    // Taken from the listing, not from the intent, so role checks use the real owner.
    private var currentListingSellerId = ""
    // The XML label, saved because the same button is relabelled "Rate Seller" later.
    private var confirmPurchaseDefaultText: CharSequence = "Confirm Purchase"
    // Auto-prompt for the rating at most once per visit, so dismissing it is not immediately
    // undone by the next snapshot. Reset in onStop.
    private var ratingPromptShownForVisit = false
    // Guards against a double tap submitting two ratings while the write is in flight.
    private var ratingSubmissionInProgress = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_chat_conversation)
        setupWindowInsets()

        findViewById<ImageButton>(R.id.chatBackButton).setOnClickListener { finish() }

        setupMessages()
        setupSendButton()
        setupSellerConfirmation()
        setupListingHeader()
    }

    /**
     * Keeps the composer above the keyboard and the header below the status bar. The base
     * padding is captured once because inset callbacks fire repeatedly and padding is additive.
     */
    private fun setupWindowInsets() {
        val root = findViewById<View>(R.id.main)
        val baseTop = root.paddingTop
        val baseBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            // The keyboard and the navigation bar occupy the same space, so take the larger
            // rather than the sum, otherwise the composer sits too high while typing.
            val bottomInset = max(systemBars.bottom, imeBottom)
            view.updatePadding(
                left = systemBars.left,
                top = baseTop + systemBars.top,
                right = systemBars.right,
                bottom = baseBottom + bottomInset
            )
            if (imeBottom > 0 && ::messageAdapter.isInitialized && messageAdapter.itemCount > 0) {
                // Opening the keyboard shrinks the list; posted so the scroll happens after the
                // new padding has been measured, keeping the newest message visible.
                messagesRecyclerView.post {
                    messagesRecyclerView.scrollToPosition(messageAdapter.itemCount - 1)
                }
            }
            insets
        }
    }

    // --------------------------------------------------
    // SELLER AND BUYER PURCHASE CONFIRMATION
    // --------------------------------------------------

    /**
     * Wires the handshake controls: the seller's "confirm sale" card and the buyer's
     * "confirm purchase" / "report issue" card. Every handler re-checks the role and the current
     * stage, because a button can still be on screen when a snapshot has already moved the sale on.
     */
    private fun setupSellerConfirmation() {
        val sellerButton = findViewById<View>(R.id.confirmSaleButton)
        val sellerCard = findViewById<View>(R.id.chatSellerConfirmCard)
        val buyerCard = findViewById<View>(R.id.chatBuyerConfirmCard)
        val confirmSale = findViewById<View>(R.id.sendSaleConfirmationButton)
        val confirmPurchase = findViewById<TextView>(R.id.confirmPurchaseButton)
        val reportIssue = findViewById<View>(R.id.reportPurchaseIssueButton)

        confirmPurchaseDefaultText = confirmPurchase.text
        // Only preview mode shows the seller control up front; for a real chat renderSaleActions
        // decides visibility once the listing (and therefore the seller's uid) is known.
        sellerButton.isVisible = isPreview
        sellerCard.isVisible = false
        buyerCard.isVisible = false

        sellerButton.setOnClickListener {
            if (!isPreview && currentUserId != currentListingSellerId) return@setOnClickListener
            sellerCard.isVisible = !sellerCard.isVisible
        }

        confirmSale.setOnClickListener {
            if (isPreview) {
                sellerCard.isVisible = false
                buyerCard.isVisible = true
                Toast.makeText(this, "Preview: Seller confirmed the exchange", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            // currentSaleTransaction != null means a sale already exists, so a second click
            // must not try to create another one. The repository enforces this too.
            if (conversationId.isBlank() || currentUserId != currentListingSellerId || currentSaleTransaction != null) {
                return@setOnClickListener
            }

            // Disabled during the write to stop duplicate submissions; the listener will move
            // the UI on when the transaction commits.
            confirmSale.isEnabled = false
            SaleTransactionRepository.confirmSale(
                conversationId = conversationId,
                onSuccess = {
                    // Ignore late confirmation feedback after this activity finishes or is destroyed.
                    if (!isFinishing && !isDestroyed) {
                        confirmSale.isEnabled = true
                        sellerCard.isVisible = false
                        Toast.makeText(this, "Waiting for buyer confirmation", Toast.LENGTH_SHORT).show()
                    }
                },
                onError = { error ->
                    if (!isFinishing && !isDestroyed) {
                        confirmSale.isEnabled = true
                        Toast.makeText(this, error.message ?: "Confirmation failed", Toast.LENGTH_LONG).show()
                    }
                }
            )
        }

        confirmPurchase.setOnClickListener {
            if (isPreview) {
                openSellerRating(preview = true)
                return@setOnClickListener
            }
            if (conversationId.isBlank()) return@setOnClickListener

            val buyerId = currentUserId
            val sale = validBuyerSale(buyerId)
            if (sale == null) {
                Toast.makeText(this, "Purchase confirmation is not available", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            // The same button serves two stages: once the buyer has confirmed receipt the only
            // remaining action is the rating, so it opens the rating dialog instead.
            if (sale.status == SaleStatus.AWAITING_RATING) {
                openSellerRating(preview = false)
                return@setOnClickListener
            }

            if (!sale.canBuyerConfirm(buyerId)) {
                Toast.makeText(this, "Purchase confirmation is not available", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            confirmPurchase.isEnabled = false
            SaleTransactionRepository.confirmPurchase(
                conversationId = conversationId,
                onSuccess = {
                    if (!isFinishing && !isDestroyed) {
                        confirmPurchase.isEnabled = true
                        Toast.makeText(this, "Purchase confirmed. Please rate the seller.", Toast.LENGTH_SHORT).show()
                    }
                },
                onError = { error ->
                    if (!isFinishing && !isDestroyed) {
                        confirmPurchase.isEnabled = true
                        Toast.makeText(this, error.message ?: "Confirmation failed", Toast.LENGTH_LONG).show()
                    }
                }
            )
        }

        reportIssue.setOnClickListener {
            if (isPreview) {
                Toast.makeText(this, "Preview only: No issue was submitted", Toast.LENGTH_SHORT).show()
            } else {
                openPurchaseIssueEmail()
            }
        }
    }

    /**
     * Returns the current sale only if it really belongs to this buyer, this listing, this chat
     * and this seller. Stale snapshots (for example after the intent changed) are rejected here
     * so no action can be taken on someone else's transaction.
     */
    private fun validBuyerSale(uid: String): SaleTransaction? =
        currentSaleTransaction?.takeIf {
            uid.isNotBlank() &&
                    it.buyerId == uid &&
                    it.listingId == listingId &&
                    it.conversationId == conversationId &&
                    it.sellerId == currentListingSellerId
        }

    // --------------------------------------------------
    // REPORT A PURCHASE ISSUE
    // --------------------------------------------------

    /**
     * Opens a pre-filled email to support instead of writing a dispute record, which keeps the
     * report out of the sale state machine. Only the buyer of a pending or awaiting-rating sale
     * may use it, so the identifiers in the draft always describe a real exchange.
     */
    private fun openPurchaseIssueEmail() {
        val uid = currentUserId
        val sale = validBuyerSale(uid)
        if (sale == null || (sale.status != SaleStatus.PENDING_BUYER && sale.status != SaleStatus.AWAITING_RATING)) {
            Toast.makeText(this, "Issue reporting is not available for this purchase", Toast.LENGTH_LONG).show()
            return
        }

        val supportEmail = getString(R.string.settings_report_email)
        val body = """
            Hello NOX Support,

            I need help with a purchase.

            Listing ID: $listingId
            Conversation ID: $conversationId
            Buyer ID: $uid
            Seller ID: ${sale.sellerId}
            Purchase status: ${sale.status}

            What happened:
            [Please describe the issue here]
        """.trimIndent()

        // ACTION_SENDTO with a mailto: uri restricts the chooser to actual email apps, so the
        // draft cannot end up in a chat or notes app.
        val emailIntent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:$supportEmail")
            putExtra(Intent.EXTRA_EMAIL, arrayOf(supportEmail))
            putExtra(Intent.EXTRA_SUBJECT, "NOX purchase issue - listing $listingId")
            putExtra(Intent.EXTRA_TEXT, body)
        }

        // startActivity throws when no email client is installed; runCatching turns that into a
        // message instead of a crash.
        runCatching {
            startActivity(Intent.createChooser(emailIntent, "Report purchase issue"))
        }.onSuccess {
            Toast.makeText(this, "Send the email draft to submit your report", Toast.LENGTH_LONG).show()
        }.onFailure {
            Toast.makeText(this, "No email app available to report this issue", Toast.LENGTH_LONG).show()
        }
    }

    // --------------------------------------------------
    // CHAT MESSAGES
    // --------------------------------------------------

    /** Creates the bubble list. Real chats start empty and are filled by the message listener. */
    private fun setupMessages() {
        messagesRecyclerView = findViewById(R.id.chatMessagesRecyclerView)
        messageAdapter = ChatMessageAdapter(
            if (listingId.isBlank()) messages.toList() else emptyList(),
            // Preview mode has no signed-in uid, so pretend to be the seller to make the sample
            // thread render with both sides.
            currentUserId.ifBlank { previewSellerId }
        )
        // stackFromEnd keeps a short conversation pinned to the bottom, like a messaging app,
        // instead of leaving the bubbles floating at the top.
        messagesRecyclerView.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        // Snapshots replace the whole list; animations on every diff would flicker.
        messagesRecyclerView.itemAnimator = null
        messagesRecyclerView.adapter = messageAdapter
    }

    /**
     * True once the seller has confirmed the exchange. Messaging stops at that point so the
     * agreed handover cannot be renegotiated inside a closed sale.
     */
    private fun isConversationClosed(): Boolean {
        val status = currentSaleTransaction?.status ?: SaleStatus.ACTIVE
        return status != SaleStatus.ACTIVE
    }

    /**
     * Wires the composer for one of three situations: a real chat (send to Firestore), a listing
     * with no conversation yet (disabled), or preview mode (append locally).
     */
    private fun setupSendButton() {
        val messageInput = findViewById<EditText>(R.id.chatMessageInput)
        val sendButton = findViewById<TextView>(R.id.chatSendButton)

        if (conversationId.isNotBlank() && listingId.isNotBlank()) {
            messageInput.isEnabled = true
            sendButton.isEnabled = true
            sendButton.alpha = 1f

            sendButton.setOnClickListener {
                // Re-checked on click, not just on render: the sale may have closed between the
                // last snapshot and this tap.
                if (isConversationClosed()) return@setOnClickListener
                val text = messageInput.text.toString().trim()
                if (text.isEmpty()) return@setOnClickListener

                // Locked until the write resolves, so one tap cannot produce two messages.
                sendButton.isEnabled = false
                messageInput.isEnabled = false

                ChatRepository.sendMessage(
                    conversationId = conversationId,
                    messageText = text,
                    onSuccess = {
                        if (!isFinishing && !isDestroyed) {
                            // Only the input is cleared; the bubble appears from the snapshot
                            // listener, so what is shown is always what Firestore stored.
                            messageInput.text.clear()
                            updateComposerLockState()
                        }
                    },
                    onError = { error ->
                        if (!isFinishing && !isDestroyed) {
                            // Restore the composer from the current sale status rather than
                            // blindly re-enabling it, and keep the text so it can be resent.
                            updateComposerLockState()
                            Toast.makeText(this, "Message failed: ${error.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                )
            }
            return
        }

        // A listing without a conversation id cannot be written to: messages live under the
        // conversation document, so the composer stays disabled rather than inventing an id.
        if (listingId.isNotBlank()) {
            messageInput.isEnabled = false
            messageInput.hint = "Messaging is not connected yet"
            sendButton.isEnabled = false
            sendButton.alpha = 0.4f
            return
        }

        // Preview mode: append to the in-memory sample thread only, nothing is persisted.
        sendButton.setOnClickListener {
            val text = messageInput.text.toString().trim()
            if (text.isNotEmpty()) {
                messages.add(ChatMessage(previewSellerId, text))
                messageAdapter.updateMessages(messages.toList())
                messageInput.text.clear()
                messagesRecyclerView.scrollToPosition(messages.lastIndex)
            }
        }
    }

    /**
     * Re-applies the composer's enabled state and hint from the sale stage. Called after every
     * send attempt and every sale snapshot, so the hint always explains why typing is blocked.
     */
    private fun updateComposerLockState() {
        // Nothing to lock in preview or when there is no real conversation to write to.
        if (isPreview || conversationId.isBlank() || listingId.isBlank()) return
        val messageInput = findViewById<EditText>(R.id.chatMessageInput)
        val sendButton = findViewById<TextView>(R.id.chatSendButton)
        val status = currentSaleTransaction?.status ?: SaleStatus.ACTIVE

        if (status == SaleStatus.ACTIVE) {
            messageInput.isEnabled = true
            messageInput.hint = "Type a message..."
            sendButton.isEnabled = true
            sendButton.alpha = 1f
        } else {
            // Closing the sale while the keyboard is open would leave it covering a disabled
            // field, so the keyboard is dismissed and focus and draft text are cleared.
            WindowCompat.getInsetsController(window, messageInput).hide(WindowInsetsCompat.Type.ime())
            messageInput.clearFocus()
            messageInput.text.clear()
            messageInput.isEnabled = false
            messageInput.hint = when (status) {
                SaleStatus.PENDING_BUYER -> "Conversation closed — awaiting buyer confirmation"
                SaleStatus.AWAITING_RATING -> "Conversation closed — awaiting buyer rating"
                SaleStatus.COMPLETED -> "Conversation closed — item sold"
                else -> "Conversation closed"
            }
            sendButton.isEnabled = false
            sendButton.alpha = 0.35f
        }
    }

    // --------------------------------------------------
    // PRODUCT INFORMATION & ITEM DETAILS DIALOG
    // --------------------------------------------------

    /**
     * Loads the listing and renders the header (other party, title, price, thumbnail). Also the
     * point where [currentListingSellerId] becomes known, which is why it re-runs the sale
     * controls: role-based visibility cannot be decided before this returns.
     */
    private fun setupListingHeader() {
        if (listingId.isBlank()) return

        val thumbnail = findViewById<ImageView>(R.id.chatItemThumbnail)
        val studentName = findViewById<TextView>(R.id.chatPersonName)
        val itemDetails = findViewById<TextView>(R.id.chatItemDetails)
        val avatar = findViewById<TextView>(R.id.chatAvatar)

        // The layout ships with sample text for previewing; clear it so a slow or failed load
        // never shows a fake seller name.
        if (studentName.text == "Amazon Cat") {
            studentName.text = ""
            itemDetails.text = ""
            avatar.text = ""
        }

        val openListingDetails = View.OnClickListener {
            // Nothing to show until the listing has loaded.
            val listing = currentListing ?: return@OnClickListener
            // Refresh afterwards: the sheet lets an owner edit or delete the listing, and the
            // header must not keep showing the old details.
            ItemDetailDialog.show(this, listing) {
                setupListingHeader()
            }
        }
        itemDetails.setOnClickListener(openListingDetails)
        thumbnail.setOnClickListener(openListingDetails)

        ListingRepo.getListing(listingId) { listing ->
            if (isFinishing || isDestroyed) return@getListing
            currentListing = listing

            if (listing == null) {
                studentName.text = "Seller unavailable"
                itemDetails.text = "Listing unavailable"
                thumbnail.setImageDrawable(null)
                return@getListing
            }

            // The header names the OTHER participant: a seller looking at their own listing
            // sees "Buyer", because the buyer's name is not stored on the listing.
            val name = if (currentUserId == listing.sellerId) {
                "Buyer"
            } else {
                listing.sellerName.ifBlank { "NOX student" }
            }

            studentName.text = name
            currentListingSellerId = listing.sellerId
            // The seller uid is only known now, so the role-dependent controls are re-rendered.
            renderSaleActions()

            // Initials instead of a profile photo: first letters of at most two words.
            avatar.text = name.trim()
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
                .take(2)
                .joinToString("") { it.first().uppercaseChar().toString() }

            itemDetails.text = "${listing.title} · \$${listing.price.toInt()}"

            // First non-blank photo is the thumbnail. Reloading only when the URL changed keeps
            // the header refresh from flickering the image on every render.
            val photoUrl = listing.imageUrls.firstOrNull { it.isNotBlank() }
            if (photoUrl != loadedThumbnailUrl) {
                loadedThumbnailUrl = photoUrl
                if (photoUrl.isNullOrBlank()) {
                    thumbnail.setImageDrawable(null)
                } else {
                    // No crossfade: this is a small persistent header, and a fade on each refresh
                    // reads as a glitch. A flat colour placeholder keeps the row height stable.
                    thumbnail.load(photoUrl) {
                        crossfade(false)
                        placeholder(R.color.nox_chip_bg)
                        error(R.color.nox_chip_bg)
                    }
                }
            }
        }
    }

    // --------------------------------------------------
    // FIRESTORE LISTENERS
    // --------------------------------------------------

    override fun onStart() {
        super.onStart()
        // The gate re-checks sign-in, verified email and the graduation access window before any
        // listener is attached, because those can change while the app is backgrounded.
        accessJob?.cancel()
        accessJob = checkAccessOnStart {
            listenForLiveMessages()
            listenForSaleStatus()
            listenForSaleRating()
        }
    }

    /** Streams the sale stage so both participants see the handshake advance without refreshing. */
    private fun listenForSaleStatus() {
        if (conversationId.isBlank() || listingId.isBlank()) return

        // Remove before re-attaching so restarting the screen cannot stack two listeners.
        saleStatusListener?.remove()
        saleStatusListener = SaleTransactionRepository.listenToTransaction(
            conversationId = conversationId,
            onUpdate = { transaction ->
                if (!isFinishing && !isDestroyed) {
                    currentSaleTransaction = transaction
                    renderSaleActions()
                }
            },
            onError = { error ->
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this, "Unable to load sale status: ${error.message}", Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    /**
     * Streams the buyer's review so the completed-sale summary appears for both sides, including
     * the seller, who did not write it.
     */
    private fun listenForSaleRating() {
        if (conversationId.isBlank() || listingId.isBlank()) return

        ratingListener?.remove()
        ratingListener = SellerRatingRepository.listenToRating(conversationId) { rating ->
            if (!isFinishing && !isDestroyed) {
                currentRatingRecord = rating
                renderSaleActions()
            }
        }
    }

    override fun onStop() {
        accessJob?.cancel()
        // Detach every listener and null the handles: a backgrounded screen must not keep
        // reading Firestore, and the handles must not be reused after removal.
        liveMessageListener?.remove()
        liveMessageListener = null
        saleStatusListener?.remove()
        saleStatusListener = null
        ratingListener?.remove()
        ratingListener = null
        // Allow the rating prompt again on the next visit, but not on every snapshot in this one.
        ratingPromptShownForVisit = false
        super.onStop()
    }

    /**
     * Attaches the real-time message listener. Each snapshot is the whole thread ordered by
     * createdAt, which is mapped to bubbles and scrolled to the newest entry.
     */
    private fun listenForLiveMessages() {
        if (conversationId.isBlank()) return
        // Rules only let participants read messages, so there is nothing to listen to without a uid.
        val uid = currentUserId.ifBlank { return }

        // The uid decides which side each bubble sits on, so it is refreshed before the first
        // snapshot arrives.
        messageAdapter.setCurrentUserId(uid)
        liveMessageListener?.remove()
        liveMessageListener = ChatRepository.listenToMessages(
            conversationId = conversationId,
            onUpdate = { records ->
                if (isFinishing || isDestroyed) return@listenToMessages
                // Being on this screen counts as reading: advance the read watermark so the inbox
                // dot clears, including for messages that arrive while the chat is open.
                ChatRepository.markConversationRead(conversationId)
                val chatMessages = records.map { record ->
                    ChatMessage(
                        senderId = record.senderId,
                        text = record.text,
                        // A just-sent message has no server timestamp yet; 0 tells the adapter to
                        // show the text without a time until the next snapshot fills it in.
                        timestampMillis = record.createdAt?.toDate()?.time ?: 0L
                    )
                }
                messageAdapter.updateMessages(chatMessages)
                if (chatMessages.isNotEmpty()) {
                    // Newest message is last because the query is ascending.
                    messagesRecyclerView.scrollToPosition(chatMessages.lastIndex)
                }
            },
            onError = { error ->
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this, "Unable to load messages: ${error.message}", Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    // --------------------------------------------------
    // SHOW CORRECT SALE BUTTONS FOR EACH USER
    // --------------------------------------------------

    /**
     * Single place that decides what each participant may see: the seller's confirm control while
     * the sale is active, the buyer's card while the sale waits on them, and the review summary
     * once it is completed. Called after any listing, sale or rating snapshot, so the UI is always
     * a function of stored state rather than of which button was last pressed.
     */
    private fun renderSaleActions() {
        if (isPreview || listingId.isBlank()) return

        updateComposerLockState()

        val uid = currentUserId
        val sellerButton = findViewById<View>(R.id.confirmSaleButton)
        val sellerCard = findViewById<View>(R.id.chatSellerConfirmCard)
        val buyerCard = findViewById<View>(R.id.chatBuyerConfirmCard)
        val confirmPurchase = findViewById<TextView>(R.id.confirmPurchaseButton)
        val ratingCard = findViewById<View>(R.id.chatRatingSummaryCard)
        val ratingTitle = findViewById<TextView>(R.id.chatRatingTitle)
        val ratingStars = findViewById<TextView>(R.id.chatRatingStars)
        val ratingReview = findViewById<TextView>(R.id.chatRatingReview)

        val isSeller = uid.isNotBlank() && currentListingSellerId.isNotBlank() && uid == currentListingSellerId
        // Ignore a snapshot that does not describe this exact listing/chat/seller pairing, which
        // can happen briefly while the header and the sale listener load at different speeds.
        val transaction = currentSaleTransaction?.takeIf {
            it.listingId == listingId &&
                    it.conversationId == conversationId &&
                    it.sellerId == currentListingSellerId
        }
        // No sale document means the chat is still in the negotiating stage.
        val status = transaction?.status ?: SaleStatus.ACTIVE
        val canAct = conversationId.isNotBlank()

        // Only the seller, only before a sale exists, can start the handshake.
        sellerButton.isVisible = canAct && isSeller && status == SaleStatus.ACTIVE
        // Collapse the seller's card as soon as it is no longer their turn, so a stale open card
        // cannot be used after the stage moved on.
        if (!isSeller || status != SaleStatus.ACTIVE) {
            sellerCard.isVisible = false
        }

        // The buyer is identified by the sale document, not by "not the seller", so a passer-by
        // who can read the listing gets no controls at all.
        val isBuyer = transaction != null && uid == transaction.buyerId
        val buyerNeedsAction = status == SaleStatus.PENDING_BUYER || status == SaleStatus.AWAITING_RATING
        buyerCard.isVisible = canAct && isBuyer && buyerNeedsAction

        // One button, two labels: confirm receipt first, then rate.
        confirmPurchase.text = if (status == SaleStatus.AWAITING_RATING) "Rate Seller" else confirmPurchaseDefaultText

        val rating = currentRatingRecord
        // Show the review only for a completed sale with a valid star count, so a partially
        // written or out-of-range record cannot render a broken summary.
        if (status == SaleStatus.COMPLETED && rating != null && rating.stars in 1..5) {
            ratingCard.isVisible = true
            ratingTitle.text = if (isSeller) "Sale Completed · Buyer Review" else "Sale Completed · Your Review"
            // Filled stars followed by empties always totals five, plus the numeric value for
            // readers who cannot distinguish the glyphs.
            ratingStars.text = "★".repeat(rating.stars) + "☆".repeat(5 - rating.stars) + " (${rating.stars}/5)"
            // The review text is optional, so hide the row entirely when it is blank.
            ratingReview.isVisible = rating.review.isNotBlank()
            ratingReview.text = rating.review
        } else {
            ratingCard.isVisible = false
        }

        // The rating is mandatory, so the buyer is prompted automatically once per visit instead
        // of having to notice the relabelled button.
        if (canAct && isBuyer && status == SaleStatus.AWAITING_RATING && !ratingPromptShownForVisit) {
            ratingPromptShownForVisit = true
            // Posted so the dialog is not shown while this render is still laying out the cards,
            // and the status is re-read in case another snapshot completed the sale meanwhile.
            window.decorView.post {
                if (!isFinishing && !isDestroyed && currentSaleTransaction?.status == SaleStatus.AWAITING_RATING) {
                    openSellerRating(preview = false)
                }
            }
        }
    }

    // --------------------------------------------------
    // MANDATORY SELLER RATING
    // --------------------------------------------------

    /**
     * Opens the mandatory rating dialog and submits the result. Only the buyer of a sale in
     * AWAITING_RATING may reach the write; preview mode just reports the chosen stars locally.
     * The dialog is dismissed by this callback, never by the dialog itself, so a failed write
     * leaves the input on screen to retry.
     */
    private fun openSellerRating(preview: Boolean) {
        if (!preview) {
            val sale = validBuyerSale(currentUserId)
            if (sale == null || sale.status != SaleStatus.AWAITING_RATING) {
                Toast.makeText(this, "Rating is not available until purchase is confirmed", Toast.LENGTH_LONG).show()
                return
            }
        }

        SellerRatingDialog.show(this) { stars, review, dialog ->
            if (preview) {
                Toast.makeText(this, "Preview: $stars-star rating selected", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                findViewById<View>(R.id.chatBuyerConfirmCard).isVisible = false
                return@show
            }

            // One write at a time: the repository would reject a duplicate anyway, but this
            // avoids a second confusing error toast from a double tap.
            if (ratingSubmissionInProgress) return@show
            ratingSubmissionInProgress = true

            SellerRatingRepository.submitRating(
                conversationId = conversationId,
                stars = stars,
                review = review,
                onSuccess = {
                    ratingSubmissionInProgress = false
                    // Dismiss only now that the sale is completed; the rating listener will show
                    // the summary card and the composer stays locked.
                    dialog.dismiss()
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this, "Rating submitted successfully!", Toast.LENGTH_LONG).show()
                    }
                },
                onError = { error ->
                    // Clear the guard but keep the dialog open so the buyer can retry.
                    ratingSubmissionInProgress = false
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this, error.message ?: "Unable to save rating", Toast.LENGTH_LONG).show()
                    }
                }
            )
        }
    }
}