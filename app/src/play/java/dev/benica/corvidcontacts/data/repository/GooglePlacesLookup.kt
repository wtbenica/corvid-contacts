// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.repository

import android.content.Context
import android.util.Log
import com.google.android.libraries.places.api.Places
import com.google.android.libraries.places.api.model.AutocompleteSessionToken
import com.google.android.libraries.places.api.model.Place
import com.google.android.libraries.places.api.net.FetchPlaceRequest
import com.google.android.libraries.places.api.net.FindAutocompletePredictionsRequest
import com.google.android.libraries.places.api.net.PlacesClient
import dev.benica.corvidcontacts.BuildConfig
import dev.benica.corvidcontacts.data.model.StructuredAddress
import kotlinx.coroutines.tasks.await

/** Address lookup through the Google Places SDK. */
class GooglePlacesLookup(context: Context) : PlacesLookup {
    private val placesClient: PlacesClient by lazy { Places.createClient(context) }

    override suspend fun suggestions(query: String): List<AddressSuggestion> {
        val token = AutocompleteSessionToken.newInstance()
        val request = FindAutocompletePredictionsRequest
            .builder()
            .setSessionToken(token)
            .setQuery(query)
            .build()

        return try {
            val response = placesClient
                .findAutocompletePredictions(request)
                .await()
            response.autocompletePredictions.map { prediction ->
                AddressSuggestion(
                    id = prediction.placeId,
                    displayTitle = prediction
                        .getPrimaryText(null)
                        .toString(),
                    displaySubtitle = prediction
                        .getSecondaryText(null)
                        .toString(),
                    source = SuggestionSource.GOOGLE
                )
            }
        } catch (e: Exception) {
            Log.e(
                TAG,
                "Google Autocomplete failed",
                e
            )
            emptyList()
        }
    }

    override suspend fun resolve(suggestion: AddressSuggestion): StructuredAddress? {
        val fields = listOf(
            Place.Field.ADDRESS_COMPONENTS,
            Place.Field.DISPLAY_NAME
        )
        val request = FetchPlaceRequest.newInstance(
            suggestion.id,
            fields
        )

        return try {
            val response = placesClient
                .fetchPlace(request)
                .await()
            val place = response.place
            val components = place.addressComponents?.asList() ?: return null

            var streetNumber = ""
            var route = ""
            var city = ""
            var state = ""
            var zip = ""
            var country = ""

            for (component in components) {
                when {
                    component.types.contains("street_number") -> streetNumber = component.name
                    component.types.contains("route") -> route = component.name
                    component.types.contains("locality") -> city = component.name
                    component.types.contains("administrative_area_level_1") -> state =
                        component.shortName ?: component.name

                    component.types.contains("postal_code") -> zip = component.name
                    component.types.contains("country") -> country = component.name
                }
            }

            StructuredAddress(
                type = "HOME",
                street = listOfNotNull(
                    streetNumber,
                    route
                )
                    .joinToString(" ")
                    .trim(),
                city = city.ifBlank { null },
                state = state.ifBlank { null },
                postalCode = zip.ifBlank { null },
                country = country.ifBlank { null }
            )
        } catch (e: Exception) {
            Log.e(
                TAG,
                "Place resolution failed",
                e
            )
            null
        }
    }

    private companion object {
        const val TAG = "GooglePlacesLookup"
    }
}

/**
 * Initializes the Places SDK (New) and returns the lookup. Without an API key (none in
 * local.properties) the SDK stays uninitialized, since initializing with an empty key crashes.
 */
fun createPlacesLookup(context: Context): PlacesLookup {
    if (BuildConfig.GOOGLE_PLACES_API_KEY.isNotBlank() && !Places.isInitialized()) {
        Places.initializeWithNewPlacesApiEnabled(
            context,
            BuildConfig.GOOGLE_PLACES_API_KEY
        )
    }
    return GooglePlacesLookup(context)
}
