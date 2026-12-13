# Lecturn

An Android ebook reader for self-hosted libraries. It reads **OPDS** catalogs and has native support for **[Grimmory](https://github.com/grimmory-tools/grimmory)** servers.

<p>
  <img src="docs/screenshots/library.png" alt="Library with the Continue reading card" width="200">
  <img src="docs/screenshots/reader.png" alt="Reading The Secret Garden with the controls showing" width="200">
  <img src="docs/screenshots/reader-immersive.png" alt="Distraction-free reading" width="200">
  <img src="docs/screenshots/catalog.png" alt="Browsing a Grimmory shelf" width="200">
  <img src="docs/screenshots/reader-settings.png" alt="Reader settings in night mode" width="200">
</p>

## Features

- **Grimmory:** sign in with your normal account, browse *Continue reading*, *Recently added*, libraries and shelves, search, and download books.
  - Reading progress syncs both ways with Grimmory, including its web reader.
  - EPUB progress also syncs with KOReader and [CrossPoint](https://github.com/crosspoint-reader/crosspoint-reader) e-readers through Grimmory's KOReader sync, to the exact paragraph (see [Syncing with an e-reader](#syncing-with-an-e-reader)).
- **OPDS 1.x (Atom) and OPDS 2.0 (JSON):** navigation feeds, paging and OpenSearch. HTTP basic auth works too, so it covers Calibre-Web, Kavita, Komga, Grimmory's OPDS endpoint and public catalogs.
- **EPUB reader** (built on [Readium](https://github.com/readium/kotlin-toolkit)):
  - Paper, sepia and night themes.
  - Text size, font, margins, line spacing and justification.
  - Paginated or scrolling layout, with a table of contents and a page slider.
  - Tap or volume-key page turns.
- **PDF and CBZ reader:** swipe or tap to turn pages, pinch or double-tap to zoom.
- **Local library:** cover grid, a *Continue reading* card, sorting, and import from the device.
  - Opening `.epub`, `.pdf` or `.cbz` files from other apps also works.

## Privacy

Lecturn has no ads, tracking or analytics. It only connects to the catalogs and Grimmory servers you add.
- **Passwords and login tokens:** stored on your phone, encrypted with a key kept in the Android Keystore.
- **Phone backups:** only reading preferences are included. Saved servers and downloaded books stay on the device.

## Support development

Lecturn is free and open source. If it's useful to you and you'd like to support its development, you can [buy me a coffee on Ko-fi](https://ko-fi.com/zakholt). It's entirely optional and always appreciated.

## Install with Obtainium

[<img src="docs/badge_obtainium.png" alt="Get it on Obtainium" height="48">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22com.zakjholt.lecturn%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fzakjholt%2Flecturn%22%2C%22author%22%3A%22zakjholt%22%2C%22name%22%3A%22Lecturn%22%7D)

Tap the badge on your phone, or in [Obtainium](https://github.com/ImranR98/Obtainium) tap **Add app** and enter `https://github.com/zakjholt/lecturn`.

Every push to `main` builds a signed APK and publishes it as a GitHub release (`v0.1.<build>`). Obtainium picks these up as updates.

## Signing

Releases are signed with a private key held only in this repository's Actions secrets. The release build fails rather than ship an APK signed any other way.

Signing certificate SHA-256:

```
DE:3A:AD:33:4F:F7:DD:2C:84:A9:30:5A:F3:01:E6:DC:C8:18:46:98:56:7C:32:0F:5F:D2:38:3B:FA:54:CC:40
```

You can check an installed copy against this fingerprint with [AppVerifier](https://github.com/soupslurpr/AppVerifier). Each release's notes list the fingerprint too.

Releases v0.1.6 and earlier were signed with a public test key that was committed to this repo. Treat that key as compromised. If you installed one of those builds, uninstall it and install the latest release.

## Building locally

```sh
./gradlew :app:assembleDebug
```

This needs JDK 17+ and the Android SDK (compileSdk 36).

## Syncing with an e-reader

Lecturn can share EPUB reading positions with a CrossPoint or KOReader e-reader through Grimmory's KOReader sync server:

1. **Grimmory:** open the KOReader Sync settings, enable sync, and set a KOReader username and password. Your account needs Grimmory's KOReader sync permission.
2. **CrossPoint:** go to **Settings → Connectivity → CrossPoint Sync** and set:
   - **Sync Server URL:** `https://books.example.com/api/koreader` (your Grimmory address plus `/api/koreader`).
   - **Server Type:** KoSync.
   - **Username** and **Password:** the KOReader login from step 1. Then run **Authenticate**.

   On KOReader, use the same URL and login under **Progress sync → Custom sync server**.
3. **Lecturn:** nothing to set up. It reads the KOReader login from your Grimmory account.

Download the book from Grimmory on both devices. Grimmory matches books by a hash of the file, so the copies must be identical.

Lecturn saves your position as you read and when you leave a book. It loads the latest position when you open the book or return to it. On CrossPoint, use **Sync Progress** in the reader menu. With CrossPoint's **Smart sync** setting, the e-reader only jumps to a position that's further into the book. To go back to an earlier position, set **Sync Behavior** to **Ask every time** and choose **Apply Remote**.

## Notes

- **Grimmory:** use the server's base URL, such as `https://books.example.com`. Downloads use `/api/v1/books/{id}/download`. If your account lacks download permission, Lecturn falls back to the reader content endpoint.
- **Credentials:** these are stored in the app's private storage on the device.

## License

Lecturn is free software, released under the [GNU General Public License v3.0](LICENSE).

Lecturn is an independent project and isn't affiliated with or endorsed by Grimmory or Readium.

## Fonts

Lecturn bundles [Newsreader](https://github.com/productiontype/Newsreader) and [Inter](https://github.com/rsms/inter), both under the SIL Open Font License (see `licenses/`).
