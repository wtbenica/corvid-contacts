// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.ui.contacts.contact_merge.components

import androidx.compose.runtime.compositionLocalOf

/** What to call the two sides' values, when where each came from matters. */
data class SourceLabels(val survivor: String, val absorbed: String)

val LocalSourceLabels = compositionLocalOf<SourceLabels?> { null }
