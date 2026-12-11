package io.theficos.ereader.data.library.convert

/** Version 1 of contracts/conversion-recovery.v1.json; platform scheduling stays native. */
internal fun recoveryAction(state: String, imported: Boolean): String = when (state) {
    "created" -> "upload"
    "queued", "running" -> "poll"
    "ready", "review" -> if (imported) "acknowledge" else "import"
    "failed" -> "acknowledge_failure"
    "cancelled" -> "cancelled"
    "acknowledged", "expired" -> if (imported) "done" else "gone"
    else -> "poll"
}
