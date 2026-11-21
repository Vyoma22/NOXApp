// Renders expandable category filter pills for the Browse screen.

package com.example.noxapp.browse.adapters

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.noxapp.R
import com.example.noxapp.listing.data.CategoryCatalog
import com.example.noxapp.core.dp

/**
 * Horizontal row of category filter pills on Browse: "All", a few categories, and a More/Less
 * toggle that expands the row to the full catalog. The adapter holds no authority over the
 * selection; Browse owns it and pushes it back in through [updateState] after every change.
 */
class PillChipAdapter(
    private val onCategorySelected: (String?) -> Unit,
    private val onExpansionToggle: () -> Unit
) : RecyclerView.Adapter<PillChipAdapter.ViewHolder>() {
    private var selectedCategory: String? = null
    private var expanded = false

    /** The pill layout's root is the TextView itself, so the holder needs no findViewById. */
    class ViewHolder(val text: TextView) : RecyclerView.ViewHolder(text)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder = ViewHolder(
        LayoutInflater.from(parent.context).inflate(R.layout.item_pill_chip, parent, false) as TextView
    )

    override fun getItemCount(): Int = if (expanded) CATEGORIES.size + 2 else COLLAPSED_CHIPS

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val text = holder.text
        val context = text.context
        // The toggle is always the last chip and position 0 is "All", so the category
        // list is offset by one when mapping positions to names.
        val isToggle = position == itemCount - 1
        val category = if (position == 0 || isToggle) null else CATEGORIES[position - 1]
        // Collapsed, the selected category may sit behind the toggle. Highlighting the
        // toggle keeps the active filter visible even when its own chip is off screen.
        val hiddenSelection = !expanded && CATEGORIES.drop(3).any {
            it.equals(selectedCategory, ignoreCase = true)
        }
        val selected = when {
            isToggle -> hiddenSelection
            category == null -> selectedCategory == null
            else -> category.equals(selectedCategory, ignoreCase = true)
        }
        val label = when {
            isToggle -> context.getString(if (expanded) R.string.browse_less else R.string.browse_more)
            category == null -> context.getString(R.string.browse_all)
            else -> category
        }
        text.text = label
        text.isSelected = selected
        text.contentDescription = if (isToggle && hiddenSelection) {
            context.getString(R.string.browse_more_selected, label, selectedCategory)
        } else label
        text.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(
            context, if (selected) R.color.nox_primary_green else R.color.nox_field_bg
        ))
        val foreground = ContextCompat.getColor(
            context, if (selected) R.color.white else R.color.nox_dark_green
        )
        text.setTextColor(foreground)
        // Every pip carries the same icon it uses on Home and in the post spinner.
        val icon = when {
            // The chips expand horizontally, so point along the row rather than up/down.
            isToggle -> if (expanded) R.drawable.ic_chevron_left else R.drawable.ic_chevron_right
            category == null -> CategoryCatalog.ALL.iconResId
            else -> CategoryCatalog.iconFor(category)
        }
        text.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        text.compoundDrawablePadding = context.dp(6)
        text.compoundDrawableTintList = ColorStateList.valueOf(foreground)
        text.setOnClickListener {
            if (isToggle) {
                onExpansionToggle()
            } else {
                onCategorySelected(category)
            }
        }
    }

    /**
     * Pushes the new selection and expansion state from Browse. Uses targeted range
     * notifications when the row grows or shrinks so RecyclerView can animate the change.
     */
    @SuppressLint("NotifyDataSetChanged")
    fun updateState(category: String?, isExpanded: Boolean) {
        val wasExpanded = expanded
        selectedCategory = category
        expanded = isExpanded
        when {
            // Only the selection moved: every chip can be rebound without losing a frame.
            wasExpanded == isExpanded -> notifyDataSetChanged()
            // Reveal or hide the categories behind the toggle, then relabel it "Less" or "More".
            else -> {
                // The hidden categories slot in just before the toggle (index COLLAPSED_CHIPS - 1);
                // CATEGORIES.size - 3 of them exist because the first three are always shown.
                if (isExpanded) {
                    notifyItemRangeInserted(COLLAPSED_CHIPS - 1, CATEGORIES.size - 3)
                } else {
                    notifyItemRangeRemoved(COLLAPSED_CHIPS - 1, CATEGORIES.size - 3)
                }
                notifyItemChanged(itemCount - 1)
            }
        }
    }

    companion object {
        // One canonical list, shared with Home and the post spinner.
        val CATEGORIES: List<String> = CategoryCatalog.NAMES

        // All + the first three categories + the toggle.
        private const val COLLAPSED_CHIPS = 5
    }
}
