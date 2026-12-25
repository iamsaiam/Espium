package com.aroet.espium.browser

import com.aroet.espium.data.DownloadStatus

internal data class LiveRecordingOutcome(val status: String, val errorMessage: String)

/** Keeps an intentional stop from being labelled complete when the latest advertised segment was not committed. */
internal fun liveRecordingTailError(
    existingError: String?,
    lastAdvertisedSequence: Long?,
    lastCommittedSequence: Long?,
    streamName: String,
): String? {
    if (!existingError.isNullOrBlank()) return existingError
    if (lastAdvertisedSequence == null) return null
    if (lastCommittedSequence != null && lastCommittedSequence >= lastAdvertisedSequence) return null
    return "One or more advertised live $streamName segments weren't saved before recording stopped."
}

internal fun liveRecordingOutcome(
    incompleteReason: String?,
    limitReached: Boolean,
    streamName: String,
): LiveRecordingOutcome {
    val reason = incompleteReason?.takeIf(String::isNotBlank)
        ?: if (limitReached) "The live $streamName recording safety limit was reached." else null
    return LiveRecordingOutcome(
        status = if (reason == null) DownloadStatus.COMPLETED else DownloadStatus.PARTIAL,
        errorMessage = reason.orEmpty(),
    )
}
