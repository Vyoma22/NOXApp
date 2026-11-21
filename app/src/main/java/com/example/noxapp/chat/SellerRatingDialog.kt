// Collects and validates the buyer's seller rating after purchase confirmation.

package com.example.noxapp.chat

import android.content.Context
import android.content.DialogInterface
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.RatingBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.example.noxapp.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * The mandatory "rate your seller" popup shown after the buyer confirms a purchase.
 * It only collects and validates input; saving is left to the caller, which is why the dialog
 * hands itself back in the callback and stays open until the caller dismisses it.
 */
object SellerRatingDialog {

    /**
     * Shows the rating prompt. [onSubmit] receives the chosen stars, the trimmed optional review
     * and the dialog itself, so the caller can close it only once Firestore accepts the write.
     */
    fun show(
        context: Context,
        onSubmit: (
            stars: Int,
            review: String,
            dialog: AlertDialog
        ) -> Unit
    ) {

        // Load the rating layout we created.
        val view = LayoutInflater.from(context)
            .inflate(R.layout.dialog_rate_seller, null)

        val ratingBar =
            view.findViewById<RatingBar>(
                R.id.sellerRatingBar
            )

        val reviewInput =
            view.findViewById<EditText>(
                R.id.sellerReviewInput
            )

        val requiredText =
            view.findViewById<TextView>(
                R.id.ratingRequiredText
            )

        // Create the popup.
        // The positive button gets a null listener so AlertDialog does not auto-dismiss it; the
        // real listener is attached below, which lets a rejected rating keep the dialog open
        // with the input intact. Back keeps the default dismiss behaviour.
        val dialog = MaterialAlertDialogBuilder(context)
            .setView(view)
            .setNegativeButton("Back", null)
            .setPositiveButton(
                "Submit Rating & Finish",
                null
            )
            .create()

        // getButton() only returns a view once the dialog is shown, so the override has to wait
        // for this callback rather than being set on the builder.
        dialog.setOnShowListener {

            val submitButton = dialog.getButton(
                DialogInterface.BUTTON_POSITIVE
            )

            submitButton.setOnClickListener {

                val stars = ratingBar.rating.toInt()
                val review = reviewInput.text
                    .toString()
                    .trim()

                // A rating is required.
                // RatingBar.rating is a float and starts at 0, so an untouched bar fails this
                // check. The review text stays optional.
                if (stars !in 1..5) {

                    requiredText.text =
                        "Please select 1 to 5 stars"

                    requiredText.setTextColor(
                        android.graphics.Color.RED
                    )

                    return@setOnClickListener
                }

                // Pass the results to the caller.
                // The caller saves the rating to Firebase.
                onSubmit(stars, review, dialog)

                // Don't close automatically.
                // The caller dismisses this dialog only after Firebase
                // confirms the rating was saved, so a failed write can be retried.
            }
        }

        dialog.show()
    }
}
