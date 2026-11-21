// Shares bottom-tab navigation, selection handling, and chat unread badges.

package com.example.noxapp.core

import android.app.Activity
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.noxapp.R
import com.example.noxapp.browse.BrowseActivity
import com.example.noxapp.chat.ChatInboxActivity
import com.example.noxapp.chat.ChatRepository
import com.example.noxapp.home.MainActivity
import com.example.noxapp.postlisting.PostListingActivity
import com.example.noxapp.profile.ProfileActivity
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration

/**
 * The five bottom tabs, mapping each menu item id to its Activity. Every tabbed screen shares
 * this one map so navigation, highlighting and the badge stay consistent across the app.
 */
enum class NavTab(val itemId: Int, val screen: Class<out Activity>) {
    HOME(R.id.navHome, MainActivity::class.java),
    BROWSE(R.id.navBrowse, BrowseActivity::class.java),
    POST(R.id.navPost, PostListingActivity::class.java),
    CHAT(R.id.navChat, ChatInboxActivity::class.java),
    PROFILE(R.id.navProfile, ProfileActivity::class.java);

    companion object {
        /** Resolves a tapped menu id back to its tab; null for ids outside the tab menu. */
        fun forItemId(itemId: Int): NavTab? = entries.firstOrNull { it.itemId == itemId }
    }
}

/**
 * Switches tabs without stacking duplicates: CLEAR_TOP + SINGLE_TOP reuse an existing instance
 * of the destination (delivering onNewIntent) and clear anything above it. The current screen
 * is finished so the task holds only Home plus the visible tab; MainActivity is kept as the
 * root so Back from any tab lands on Home instead of exiting the app.
 */
fun Activity.openTab(destination: NavTab) {
    startActivity(
        Intent(this, destination.screen)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    )
    if (this !is MainActivity) finish()
}

/**
 * Wires one screen's bottom bar: highlight, tab navigation, re-tap behaviour, and the chat
 * unread badge. Every tabbed screen routes through here so the policy lives in one place.
 *
 * [barId] is this layout's BottomNavigationView, [currentTab] is the tab this screen represents
 * (highlighted, and taps on it are treated as reselects), [onReselect] runs when the user taps
 * the current tab again (e.g. scroll to top, or close the map), and [navigate] can be overridden
 * by screens that need a different transition than [openTab].
 */
fun ComponentActivity.wireTabBar(
    barId: Int,
    currentTab: NavTab,
    onReselect: () -> Unit,
    navigate: (NavTab) -> Unit = { openTab(it) }
) {
    val bar = findViewById<BottomNavigationView>(barId)
    bar.selectedItemId = currentTab.itemId
    bar.setOnItemSelectedListener { item ->
        val destination = NavTab.forItemId(item.itemId)
        if (destination != null && destination != currentTab) {
            // post lets Material finish handling the tap (highlight, ripple) before the
            // Activity transition starts, instead of navigating inside its callback.
            bar.post { navigate(destination) }
        }
        // Returning true tells Material the item is selected, so the highlight moves even
        // though this screen is about to be replaced.
        true
    }
    bar.setOnItemReselectedListener { item ->
        // Guard against a reselect landing while the screen is already on its way out.
        if (item.itemId == currentTab.itemId && !isFinishing && !isDestroyed) onReselect()
    }

    var unreadListener: ListenerRegistration? = null

    // Lifecycle-driven so the badge works on every tab without each screen writing its own
    // listener code, and no Firestore connection is held while the screen is backgrounded.
    lifecycle.addObserver(LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> {
                val uid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
                if (uid.isNotBlank() && unreadListener == null) {
                    unreadListener = ChatRepository.listenToMyConversations(
                        userId = uid,
                        onUpdate = { threads ->
                            if (isFinishing || isDestroyed) return@listenToMyConversations
                            // Unread means: someone else sent the last message and it arrived
                            // after this user's last-read marker for that thread. Our own
                            // messages never light the badge.
                            val hasUnread = threads.any { thread ->
                                val lastMsgAt = thread.lastMessageAt?.toDate()?.time ?: 0L
                                val lastReadAt = thread.lastReadAt[uid]?.toDate()?.time ?: 0L
                                thread.lastMessage.isNotBlank() &&
                                        thread.lastSenderId.isNotBlank() &&
                                        thread.lastSenderId != uid &&
                                        lastMsgAt > lastReadAt
                            }
                            updateChatTabBadge(bar, hasUnread)
                        },
                        onError = { /* Ignore badge errors silently */ }
                    )
                }
            }
            Lifecycle.Event.ON_RESUME -> {
                // Re-assert this screen's highlight: a tap moved the selection before the
                // navigation happened, and returning via Back must still show the right tab.
                if (bar.selectedItemId != currentTab.itemId) {
                    bar.selectedItemId = currentTab.itemId
                }
            }
            Lifecycle.Event.ON_STOP -> {
                // Drop the listener while backgrounded to save reads and battery; ON_START
                // reattaches it.
                unreadListener?.remove()
                unreadListener = null
            }
            else -> Unit
        }
    })
}

/**
 * Shows a plain dot (clearNumber removes any count) in the app's green on the Chat tab when
 * something is unread. Hiding instead of removing lets Material reuse the same badge drawable.
 */
private fun updateChatTabBadge(bar: BottomNavigationView, hasUnread: Boolean) {
    if (hasUnread) {
        bar.getOrCreateBadge(R.id.navChat).apply {
            isVisible = true
            clearNumber()
            backgroundColor = ContextCompat.getColor(bar.context, R.color.nox_primary_green)
        }
    } else {
        bar.getBadge(R.id.navChat)?.isVisible = false
    }
}