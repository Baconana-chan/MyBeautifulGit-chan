package org.baconana.mybeautifulgit_chan.domain.forge

/**
 * One target of a completed publish run. [command] is the exact argv summary
 * after redaction; [message] is a bounded, redacted error or status text.
 */
data class PublishRunEntry(
    val remote: String,
    val refspec: String,
    val command: String,
    val succeeded: Boolean,
    val durationMs: Long,
    val message: String = "",
)

/**
 * A persisted publish run. The journal is append-only from the UI's point of
 * view: it records what was sent and what happened. It never promises a rollback
 * of a push.
 */
data class PublishRun(
    val id: String,
    val startedAtEpochMillis: Long,
    val sourceBranch: String,
    val setUpstream: Boolean,
    val results: List<PublishRunEntry>,
) {
    val succeeded: Int get() = results.count { it.succeeded }
    val failed: Int get() = results.count { !it.succeeded }
    val total: Int get() = results.size
}
