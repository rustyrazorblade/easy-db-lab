package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.TimeWindow
import java.time.Duration

/**
 * A [ProfileQueryService] that answers each series read with [series] and records it, for command
 * tests. A fake rather than a Mockito mock, because Mockito cannot stub a Kotlin `Result`.
 */
class FakeProfileQueryService(
    var series: Result<List<ProfileSeries>> = Result.success(emptyList()),
) : ProfileQueryService {
    /** One series read: what was asked, over which window, with which deadline. */
    data class SeriesRead(
        val criteria: ProfileCriteria.Filter,
        val window: TimeWindow,
        val timeout: Duration,
    )

    /** Every series read, oldest first. */
    val seriesReads = mutableListOf<SeriesRead>()

    override fun series(
        criteria: ProfileCriteria.Filter,
        window: TimeWindow,
        timeout: Duration,
    ): Result<List<ProfileSeries>> {
        seriesReads += SeriesRead(criteria, window, timeout)
        return series
    }
}
