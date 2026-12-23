package com.cairnlabs.core.backup.drive

/**
 * What the app does with the answer of Google's account screen (P29.1). Before
 * P29.1 only an OK answer was passed on, so a screen Google itself closed with
 * an error (on the S25: `UNREGISTERED_ON_API_CONSOLE` for a build with no
 * OAuth client) looked like the owner backing out, and the page said nothing.
 */
enum class GoogleScreenAnswer {
    /** Read the answer's intent: Google's own status in it says granted, cancelled or failed. */
    READ,

    /** The owner closed the screen: nothing changes and nothing is said. */
    BACKED_OUT,

    /** The screen ended in a way no owner action explains: the page says it could not connect. */
    FAILED,
}

/** Android's `RESULT_OK` and `RESULT_CANCELED`, here so the mapping is a plain JVM test. */
const val SCREEN_RESULT_OK = -1
const val SCREEN_RESULT_CANCELED = 0

/**
 * The answer for a screen that ended with [resultCode] and an intent ([hasData]):
 * - any intent is read, whatever the code, since Google puts its error status in one;
 * - no intent with "cancelled" is the owner backing out;
 * - no intent with "OK" or any other code is a failure.
 */
fun googleScreenAnswer(resultCode: Int, hasData: Boolean): GoogleScreenAnswer = when {
    hasData -> GoogleScreenAnswer.READ
    resultCode == SCREEN_RESULT_CANCELED -> GoogleScreenAnswer.BACKED_OUT
    else -> GoogleScreenAnswer.FAILED
}

/**
 * Google's status from a read intent that did not give a result: only "cancelled" ([CANCELED_STATUS], the
 * owner closed it) is a back-out; every other status is a failure the owner is told about.
 */
fun googleStatusIsBackOut(statusCode: Int): Boolean = statusCode == CANCELED_STATUS

/** `CommonStatusCodes.CANCELED`. */
const val CANCELED_STATUS = 16
