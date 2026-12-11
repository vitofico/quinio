package io.theficos.ereader.ui.settings

/** IDs captured for the preview keep newer device-only work out of an already-open confirmation. */
data class GuestImportPreview(
    val ownerScope: String,
    val destination: String,
    val progressDocumentIds: List<Long>,
    val highlightIds: List<String>,
    val sessionIds: List<Long>,
)
data class GuestImportChoices(val progress: Boolean, val highlights: Boolean, val history: Boolean)
data class GuestImportUiState(val preview: GuestImportPreview? = null, val busy: Boolean = false, val failed: Boolean = false)
