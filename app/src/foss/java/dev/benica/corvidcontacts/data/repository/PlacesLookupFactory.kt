// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.repository

import android.content.Context

/** The foss build has no Google Places lookup. */
fun createPlacesLookup(context: Context): PlacesLookup? = null
