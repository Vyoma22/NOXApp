// Validates required listing form fields and parses entered prices.

package com.example.noxapp.postlisting

/**
 * Required-field rules for the post listing form.
 *
 * Pure Kotlin on purpose: no Android imports, so the rules can be unit tested on the JVM.
 * The activity maps the returned fields and errors to its inline error views.
 */
object PostListingValidator {

    /** Fields of the post listing form, in the order they appear on screen. */
    enum class Field {
        MEDIA,
        TITLE,
        CATEGORY,
        PRICE,
        CONDITION,
        DESCRIPTION
    }

    /** Why a field failed validation. */
    enum class Error {
        MEDIA_REQUIRED,
        TITLE_REQUIRED,
        CATEGORY_REQUIRED,
        PRICE_INVALID,
        CONDITION_REQUIRED,
        DESCRIPTION_REQUIRED
    }

    /** A snapshot of the values entered in the form. */
    data class Input(
        val hasMedia: Boolean,
        val title: String,
        val priceText: String,
        val description: String,
        val category: String,
        val condition: String
    )

    /**
     * Returns every field that fails validation, in form order.
     * An empty map means the form is valid.
     */
    fun validate(input: Input): Map<Field, Error> {
        // LinkedHashMap preserves insertion order, so errors come back in form order and the
        // activity can focus and scroll to the first (topmost) invalid field.
        val errors = linkedMapOf<Field, Error>()

        // Buyers cannot judge an item with no picture, so at least one photo or video is required.
        if (!input.hasMedia) errors[Field.MEDIA] = Error.MEDIA_REQUIRED
        // Title and category drive Browse search and filtering; a blank would make the listing
        // unreachable or uncategorizable.
        if (input.title.isBlank()) errors[Field.TITLE] = Error.TITLE_REQUIRED
        if (input.category.isBlank()) errors[Field.CATEGORY] = Error.CATEGORY_REQUIRED

        // Reject unparseable or negative prices. Zero stays valid so students can give items away.
        val price = parsePrice(input.priceText)
        if (price == null || price < 0) errors[Field.PRICE] = Error.PRICE_INVALID

        // Condition and description are required so a buyer knows what they are agreeing to
        // pick up before contacting the seller.
        if (input.condition.isBlank()) errors[Field.CONDITION] = Error.CONDITION_REQUIRED
        if (input.description.isBlank()) errors[Field.DESCRIPTION] = Error.DESCRIPTION_REQUIRED

        return errors
    }

    /**
     * Parses the price field. Accepts a leading "$" and surrounding spaces, returning null
     * when the text is blank or not a number. A zero price is valid; see [validate].
     */
    fun parsePrice(priceText: String): Double? =
        // toDoubleOrNull turns bad input into null (a field error) instead of a thrown exception.
        priceText.trim().replace("$", "").toDoubleOrNull()
}
