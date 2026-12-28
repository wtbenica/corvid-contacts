<!-- SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0 -->

# Corvid Contacts

Corvid Contacts is an Android contacts manager for Nextcloud and other CardDAV servers. It also works
entirely on your device, without an account or a server. It has no ads, analytics or trackers. It
requires Android 9 or later.

## Features

- Sync with your own Nextcloud or CardDAV server, keep contacts on the device, or both.
- Edit and delete contacts while the server can't be reached. Changes sync later.
- Use several address books, each with its own color and icon.
- Merge duplicate contacts and choose what to keep.
- Import and export vCard files, and share contacts as a vCard or QR code.
- Optionally share an address book with your phone's contacts, so your dialer and messaging apps show
  names and photos.
- Optionally get birthday reminders.

## Get the app

**Google Play:** Corvid Contacts is a paid app on
[Google Play](https://play.google.com/store/apps/details?id=dev.benica.corvidcontacts).

**Google-free APK:** for phones without Google services, download the APK from
[Releases](https://github.com/wtbenica/corvid-contacts/releases). It has no Google Play services and
no Google Places address lookup, so address lookup uses Photon or is turned off.

The two builds are signed with different keys, so one can't be installed over the other. Uninstalling
either one deletes its local data. Before you switch, sync your contacts or export them.

## Build from source

You need the Android SDK. The app has two build flavors:

| Flavor | Contents                                       |
|--------|------------------------------------------------|
| `foss` | No Google Play services or Google Places.      |
| `play` | Adds the optional Google Places address lookup. |

To build the Google-free debug APK:

```bash
./gradlew :app:assembleFossDebug
```

To run its unit tests:

```bash
./gradlew :app:testFossDebugUnitTest
```

For Google Places in a `play` build, set `GOOGLE_PLACES_API_KEY` in `local.properties`.

## License

The source code is available under the [PolyForm Noncommercial License 1.0.0](LICENSE), so you can use
and change it for noncommercial purposes. The app as distributed through app stores is also subject to
the [end user license agreement](EULA.md).

See also the [privacy policy](PRIVACY_POLICY.md) and the [changelog](CHANGELOG.md).
