// Renders Home's category chips and their single-selection state.

package com.example.noxapp.home.adapters

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.noxapp.R
import com.example.noxapp.listing.data.CategoryItem
import com.google.android.material.card.MaterialCardView

/**
 * Home screen's horizontal category chips. Single selection: the selected flag lives on the
 * shared [CategoryItem] models rather than in the adapter, so the highlight survives rebinds
 * and MainActivity can reset it with setSelected(0) ("All" is always first).
 */
class CategoryAdapter(
    private var categories: List<CategoryItem>,
    private val onCategoryClick: (CategoryItem) -> Unit
) : RecyclerView.Adapter<CategoryAdapter.ViewHolder>() {

    /** Caches the card, icon and label of one chip so binds avoid repeated findViewById. */
    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val card: MaterialCardView = view.findViewById(R.id.categoryIconCard)
        val icon: ImageView = view.findViewById(R.id.categoryIconView)
        val name: TextView = view.findViewById(R.id.categoryNameView)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_category_chip, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = categories[position]
        val context = holder.itemView.context
        holder.name.text = item.name
        holder.icon.setImageResource(item.iconResId)

        // Both branches must set every color: RecyclerView recycles views, so an unselected
        // chip could otherwise inherit the green highlight of the item it replaced.
        if (item.isSelected) {
            holder.card.setCardBackgroundColor(ContextCompat.getColor(context, R.color.nox_primary_green))
            holder.icon.setColorFilter(ContextCompat.getColor(context, R.color.white))
            holder.name.setTextColor(ContextCompat.getColor(context, R.color.nox_accent_text))
        } else {
            holder.card.setCardBackgroundColor(ContextCompat.getColor(context, R.color.nox_chip_bg))
            holder.icon.setColorFilter(ContextCompat.getColor(context, R.color.nox_dark_green))
            holder.name.setTextColor(ContextCompat.getColor(context, R.color.nox_dark_green))
        }

        // The row is one accessibility node: the label already names the category, so the
        // decorative icon and the child text are not read a second time.
        holder.name.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        holder.itemView.contentDescription = if (item.isSelected) {
            context.getString(R.string.category_description_selected, item.name)
        } else {
            context.getString(R.string.category_description, item.name)
        }
        holder.itemView.isSelected = item.isSelected

        holder.itemView.setOnClickListener {
            setSelected(position)
            onCategoryClick(item)
        }
    }

    override fun getItemCount(): Int = categories.size

    /** Marks exactly one chip selected and rebinds the row; index 0 ("All") clears the filter. */
    @SuppressLint("NotifyDataSetChanged")
    fun setSelected(position: Int) {
        categories.forEachIndexed { index, cat ->
            cat.isSelected = (index == position)
        }
        notifyDataSetChanged()
    }
}
