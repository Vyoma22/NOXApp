// Calculates graduation-based account expiry in the campus time zone.

package com.example.noxapp.auth

import java.util.Calendar
import java.util.Date
import java.util.TimeZone

/**
 * Converts a graduation month into the moment the account loses access. NOX is for current
 * students, so access lasts through the end of the graduation month; the expiry is stored on
 * the profile at sign-up and compared against the clock by AuthRepo.checkAccess.
 */
object GradDate {
    // Fixed to the campus time zone so every student's access ends at the same real-world
    // moment, no matter what time zone their phone happens to be set to.
    private val campusTimeZone: TimeZone = TimeZone.getTimeZone("America/Toronto")
    /**
     * Returns midnight (Toronto time) on the first day of the month AFTER graduation.
     * Example: graduating April 2027 means access expires at 00:00 on May 1, 2027.
     * [gradMonth] is 1-12 as picked in the sign-up spinner.
     */
    fun accessExpiresAt(gradMonth: Int, gradYear: Int): Date {
        val calendar = Calendar.getInstance(campusTimeZone).apply {
            clear()                              // reset every field so the time of day is midnight
            set(gradYear, gradMonth - 1, 1) // -1 is our selection will use 1-12 for months, but calendar uses 0-11
            add(Calendar.MONTH, 1)               // adding (not month + 1) rolls December into January of the next year
        }
        return calendar.time
    }

}