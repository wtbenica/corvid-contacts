// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.repository

import dev.benica.corvidcontacts.data.model.StructuredAddress

/**
 * Address lookup backed by Google Places. Only the Play build has one; see `createPlacesLookup` in
 * each build flavor's source set.
 */
interface PlacesLookup {
    /** Autocomplete suggestions for [query]. Empty if the request fails. */
    suspend fun suggestions(query: String): List<AddressSuggestion>

    /** The full address for one of this lookup's [suggestion]s, or null if it can't be fetched. */
    suspend fun resolve(suggestion: AddressSuggestion): StructuredAddress?
}
