package com.rustyrazorblade.easydblab.common

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** This instant as an ISO-8601 date-time with its offset in [zone]: the one form a command names a time in. */
fun Instant.describeIn(zone: ZoneId): String = ZonedDateTime.ofInstant(this, zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

/** This window as `<start> to <end>`, each with its offset in [zone], for the line a command prints before its results. */
fun TimeWindow.describeIn(zone: ZoneId): String = "${start.describeIn(zone)} to ${end.describeIn(zone)}"
