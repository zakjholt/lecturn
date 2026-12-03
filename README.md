# Lecturn

An Android ebook reader for self-hosted libraries. It reads **OPDS** catalogs and has native support for **[Grimmory](https://github.com/grimmory-tools/grimmory)** servers.

## Features

- **Grimmory:** sign in with your normal account, browse *Continue reading*, *Recently added*, libraries and shelves, search, and download books.
  - Reading progress syncs both ways with Grimmory, including its web reader.
- **OPDS 1.x (Atom) and OPDS 2.0 (JSON):** navigation feeds, paging and OpenSearch. HTTP basic auth works too, so it covers Calibre-Web, Kavita, Komga, Grimmory's OPDS endpoint and public catalogs.
- **EPUB reader** (built on [Readium](https://github.com/readium/kotlin-toolkit)):
  - Paper, sepia and night themes.
  - Text size, font, margins, line spacing and justification.
  - Paginated or scrolling layout, with a table of contents and a page slider.
  - Tap or volume-key page turns.
- **PDF and CBZ reader:** swipe or tap to turn pages, pinch or double-tap to zoom.
- **Local library:** cover grid, a *Continue reading* card, sorting, and import from the device.
  - Opening `.epub`, `.pdf` or `.cbz` files from other apps also works.

## Support development

Lecturn is free and open source. If it's useful to you and you'd like to support its development, you can [buy me a coffee on Ko-fi](https://ko-fi.com/zakholt). It's entirely optional and always appreciated.

## Install with Obtainium

1. In [Obtainium](https://github.com/ImranR98/Obtainium), tap **Add app**.
2. Enter `https://github.com/zakjholt/lecturn` and add it.

Every push to `main` builds a signed APK and publishes it as a GitHub release (`v0.1.<build>`). Obtainium picks these up as updates.

## Signing

By default, CI signs release builds with `signing/lecturn-public.jks`. That key is committed to the repo on purpose, so builds work with no setup and updates install cleanly over each other. Because the key is public, anyone could sign an APK with it. Only install Lecturn from this repo's releases.

To use a private key, add these repository secrets:

| Secret | Value |
| --- | --- |
| `LECTURN_KEYSTORE_BASE64` | `base64 -w0 your.jks` |
| `LECTURN_KEYSTORE_PASSWORD` | store password |
| `LECTURN_KEY_ALIAS` | key alias |
| `LECTURN_KEY_PASSWORD` | key password (defaults to the store password) |

Changing keys means uninstalling and reinstalling once.

## Building locally

```sh
./gradlew :app:assembleDebug
```

This needs JDK 17+ and the Android SDK (compileSdk 36).

## Notes

- **Grimmory:** use the server's base URL, such as `https://books.example.com`. Downloads use `/api/v1/books/{id}/download`. If your account lacks download permission, Lecturn falls back to the reader content endpoint.
- **Credentials:** these are stored in the app's private storage on the device.

## Fonts

Lecturn bundles [Newsreader](https://github.com/productiontype/Newsreader) and [Inter](https://github.com/rsms/inter), both under the SIL Open Font License (see `licenses/`).
