package com.nuvio.app.core.time

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale

/**
 * For dates the app compares with release dates. The phone's own calendar can be Buddhist, Japanese
 * or Persian, where this year has another number.
 */
internal fun gregorianCalendar(): NSCalendar =
    NSCalendar(calendarIdentifier = requireNotNull(NSCalendarIdentifierGregorian))

/** A formatter for a fixed [pattern], whatever the phone's calendar and 12 or 24-hour setting. */
internal fun fixedDateFormatter(pattern: String): NSDateFormatter = NSDateFormatter().apply {
    locale = NSLocale(localeIdentifier = "en_US_POSIX")
    calendar = gregorianCalendar()
    dateFormat = pattern
}
