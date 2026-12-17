# Calibredroid

[![CI](https://github.com/Boverix/CalibreDroid/actions/workflows/ci.yml/badge.svg)](https://github.com/Boverix/CalibreDroid/actions/workflows/ci.yml)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

A standalone e-book library manager for Android (Kotlin and Jetpack Compose),
modelled on [calibre](https://github.com/kovidgoyal/calibre). It includes a
built-in content server that speaks calibre's API.

* **Library on this phone (default).** Add books, read their metadata and covers,
  search, sort, edit and delete them. No PC or server needed.
* **Built-in content server.** Share the phone's library over Wi-Fi. It offers a web
  page for any browser, an OPDS catalog for reader apps, KOReader progress sync, and
  calibre's `/ajax`, `/get` and `/cdb/add-book` API, so another copy of Calibredroid can
  browse it like a calibre server.
* **Optional remote mode.** Browse and download from a calibre Content Server
  running on a PC or NAS.

## How this relates to calibre

calibre is a desktop application built on Python and Qt (around a million lines,
with native extensions). It cannot be compiled for Android. Calibredroid therefore
contains no calibre code. It reimplements the parts that make sense on a phone in
Kotlin: the library, the metadata readers, the search language and the content
server API. The URL layout, JSON fields, search syntax and Digest login follow
calibre's own server (`src/calibre/srv/`), so calibre clients and this app's remote
mode work against it.

## Features

### Library on this phone

* **Add books** with the *Add books* button, which uses the system file picker and
  allows several files at once. You can also open a book with Calibredroid, or share one
  to it, from a file manager, browser download or e-mail ("Add to Calibredroid"). Supported formats: EPUB, KEPUB, AZW3, AZW, MOBI,
  PRC, PDF, FB2, CBZ, CBR, CB7, DJVU, LIT, PDB, DOCX, ODT, RTF, TXT, MD, HTML and HTMLZ.
* **Metadata read from the file:**
  * EPUB 2 and 3 OPF: title, authors, series and index (calibre and EPUB 3
    collection tags), tags, description, publisher, date, languages, rating,
    identifiers and the cover.
  * FB2: title, authors, sequence, genres, annotation, language, ISBN and the
    embedded cover.
  * MOBI and AZW3 EXTH: title, author, publisher, description, ISBN, subjects,
    date, language and the cover.
  * PDF: cover rendered from page 1.
  * Anything else: "Title - Author" taken from the file name.
* **Duplicates are handled like calibre.** A file whose title and authors match an
  existing book adds a new format to that book, and the same format again is skipped.
* **Import a calibre library folder.** In the library menu, choose *Import a calibre library
  folder*, then pick the folder that contains `metadata.db` (for example a copy on the phone,
  an SD card or a cloud drive folder). calibre's own metadata is used: title, authors,
  series and index, tags, publisher, languages, rating, identifiers, description, the
  date added and the book's UUID. Every format and the cover are copied. calibre's
  virtual libraries come along too, unless their search uses something Calibredroid's
  search lacks (such as custom columns). Custom columns are not imported. Books already in the phone library are skipped, so you can run the
  import again after adding books in calibre.
* **Browse by author, series, tag, publisher or language** with the browse button in
  the top bar, like calibre's Tag browser, with book counts and a filter. Picking an
  item shows its books. This also works for a remote calibre server.
* **Virtual libraries**, as in calibre: a named search that limits everything shown.
  Choose one with the chip above the book list (*All books* shows everything). The same
  menu creates one (or saves the current search as one) and edits or deletes it. On the
  phone library they are stored in `library.json` and shared by the server (`?vl=`). With
  a remote calibre server, its virtual libraries can be chosen; they are edited in calibre.
* **Full-text search** of the books' contents, like calibre's: *Search the text of books*
  in the library menu. Words (in any order), `"quoted phrases"` and `prefix*` searches,
  ignoring case and accents, with a highlighted snippet of each match. Books are indexed
  in the background after they are added (EPUB, KEPUB, AZW3, MOBI, AZW, FB2, FBZ, TXT and
  HTML; not PDF, comics, DRM-protected books or HUFF/CDIC-compressed MOBI files). The
  index is SQLite FTS4, in `full-text-search.db` next to the library, as in calibre.
* **Edit** title, authors, series, tags, publisher, rating, languages and description, or
  **delete** a book with all its files. Edited details and a new cover (picked from the
  phone's photos) are also **written into the book's EPUB files**, as calibre does, so
  they travel with the book.

### Editing EPUB books

On a phone-library book's page, the ⋮ menu offers, for each EPUB (or KEPUB) format:

* **Polish book…** — a subset of calibre's *Polish books*:
  * smarten punctuation (curly quotes, dashes, ellipses; code and markup are left alone);
  * remove unused CSS rules;
  * remove unused files (images, fonts and stylesheets nothing refers to);
  * rebuild the table of contents from the chapters' headings.
  A short report lists what changed.
* **Edit book** — a small editor in the spirit of calibre's *Edit book*:
  * a file list grouped as text, styles, images, fonts and other;
  * edit any text file; XHTML and XML must be well formed before a change is applied;
  * preview a chapter with its styles and images (scripts are off; nothing is loaded
    from outside the book);
  * rename a file (links to it are updated in every file) or delete it (with a warning
    listing the files that still use it);
  * edit the table of contents (titles, order, levels) or build it from headings;
  * changes stay in memory until **Save**.
* **Restore original** — the first polish or editor save keeps a copy of the file as it
  was (`ORIGINAL_EPUB.epub` in the book's folder); this puts it back, as in calibre.

The library's details stay the source of truth: changes made by hand to the OPF
metadata in the editor are not read back into the library, and the next detail edit
overwrites them.
* **Storage layout:**
  * The library lives in app storage (`files/library/`).
  * `library.json` holds the index and is written atomically.
  * `books/<id>/` holds each book's files and cover.
  * `thumbs/` holds cached thumbnails.

### Search (calibre syntax subset)

| Example | Meaning |
|---|---|
| `dune` | title, authors, series, tags or publisher contains "dune" (case and accents ignored) |
| `author:asimov`, `tags:"science fiction"` | field contains |
| `title:"=Dune"` | exact match |
| `title:"~^The "` | regular expression |
| `rating:>=4`, `series_index:<3`, `id:42` | numeric comparisons |
| `pubdate:>2000`, `date:<2024-06` | date comparisons |
| `series:true`, `tags:false`, `formats:epub`, `isbn:978…` | presence, format, identifiers |
| `asimov and not tags:robots`, `(a or b) c` | boolean logic and grouping |

You can sort by date added, title, author, published date, rating, modified date, series or size.

### Built-in content server

The server is started from the **Share on Wi-Fi** screen in the library menu. It runs as
a foreground service with a notification and a *Stop* action, and holds a Wi-Fi lock so
it keeps serving with the screen off. The screen shows the phone's addresses, for
example `http://192.168.1.50:8080`.

| Path | What |
|---|---|
| `/` and `/mobile` | Web page: search, sort, pages, download links, browsing by author/series/tag (`/browse/authors`…). Works in any browser, without JavaScript, like calibre's `/mobile` view |
| `/read/{id}[/{format}]` | **In-browser reader** for EPUB, KEPUB, AZW3, MOBI, FB2 and CBZ (foliate-js): pages, contents, progress bar, text size, night mode. The *Read* button on the web page opens it. The position is remembered in the browser, and on the phone too when changes are allowed (`/reader-position/{id}/{format}`), so reading goes on in another browser |
| `/upload` | Add books from a browser (several files at once), when changes are allowed |
| `/opds` | OPDS 1.2 catalog for KOReader, Moon+ Reader, Librera, Marvin and other readers. Like calibre's, it starts with Newest, Title, and By authors / series / tags / publishers / languages. Search through OpenSearch at `/opds/opensearch.xml` |
| `/opds2` | OPDS 2.0 (JSON) catalog with the same structure, for Thorium, Aldiko Next and other OPDS 2 apps. `/opds` also answers in JSON to clients that ask for `application/opds+json` |
| `/opds2/divina/{id}`, `/comic/{id}/{page}` | **Comic streaming** (Divina manifest): CBZ comics are read page by page without downloading the archive. Pages are in natural order (2 before 10); ComicInfo.xml's `Manga: YesAndRightToLeft` makes them right-to-left |
| `/fts/search?query=[&vl=]`, `/fts/indexing` | Full-text search with snippets, and the indexing progress. The web page has a *Search the text of books* box, and OPDS searches take `full_text=y`, as in calibre |
| `/kosync` | KOReader progress sync server (see below) |
| `/ajax/library-info` | Libraries (`Calibredroid_Library`) |
| `/ajax/search/{lib}?query=&num=&offset=&sort=&sort_order=` | Book ids for a search |
| `/ajax/books/{lib}?ids=` and `/ajax/book/{id}/{lib}` | Metadata in calibre's JSON format |
| `/get/cover/{id}/{lib}`, `/get/thumb/{id}/{lib}?sz=WxH` | Cover and cached thumbnails |
| `/get/{format}/{id}/{lib}` | The book file, with a download file name |
| `/ajax/categories/{lib}`, `/ajax/category/{hex}/{lib}`, `/ajax/books_in/{hex}/{hex}/{lib}` | calibre's Tag browser API: categories, their items with counts, and the books of an item. Names are hex-encoded, as in calibre |
| `/cdb/add-book/{job_id}/{add_duplicates}/{filename}/{lib}` | calibre's add-book endpoint (POST or PUT, the file is the body), when changes are allowed |
| `/interface-data/books-init` | What calibre's web app loads first: the first books, the virtual libraries and whether full-text search is on |

Searches, categories, the web pages and the OPDS feeds all take calibre's `vl` parameter
(a virtual library's name), and the web page and OPDS root offer a choice of them.

* **HTTPS (optional).** *Use HTTPS (self-signed certificate)* makes the server speak
  HTTPS only, with a certificate made on the phone (RSA 2048, SHA-256, valid 825 days,
  renewed automatically before it expires, for the phone's addresses). Browsers warn
  that they don't know the certificate: compare the SHA-256 fingerprint the share screen
  shows with the one the browser shows, then accept it. *Make a new certificate* replaces
  it. Another phone running Calibredroid that connects to an `https://` address it doesn't
  trust shows the certificate's fingerprint and offers *Trust and connect*; that exact
  certificate is then accepted for that server (trust on first use). Some e-reader apps
  can't accept self-signed certificates; use plain HTTP for those.
* **Login (optional).** You can set a user name and password. Digest auth is used by
  default, as in calibre, and Basic auth is available for HTTPS proxies. After five
  failed logins, the address is blocked for 10 minutes.
* **Changes are off by default.** Like calibre's `--enable-local-write`, the setting
  *Allow adding books and syncing reading positions* must be turned on before other
  devices can upload books or store KOReader positions. Everything else is read-only.
  Uploads are limited to 500 MB per request.
* **KOReader progress sync.** In KOReader, go to *Tools → Progress sync → Custom sync
  server* and enter `http://<phone>:8080/kosync`, then log in. This follows calibre's
  implementation of KOReader's sync protocol:
  * With a login set on the phone, use that username and password.
  * Without one, any username works and positions are kept per username.
  * Accounts can't be created from KOReader.
  * Wrong passwords count towards the same 5-failure ban.
  * Positions are kept in `kosync.json` next to the library, and survive restarts.
  * KOReader identifies books by a checksum of the file. The server sends books
    unchanged, so every copy downloaded from it shares one position.* **Using it from another device.** On another phone running Calibredroid, choose
  *Browse a calibre server* and enter the phone's address. In a reader app, add
  `http://<phone>:8080/opds` as an OPDS catalog.

### Remote mode (calibre Content Server)

* Connect to calibre's server over HTTP or HTTPS, including a `--url-prefix`. Digest
  and Basic logins are supported. If the server shares several libraries, you can
  switch between them.
* Books load as an infinite list of thumbnails, 50 at a time. The book page shows
  series, rating, tags, languages and the description.
* **Downloads.** Download any format with a progress bar and a cancel button, then open
  it in a reader app. Downloads keep running when you leave the book page, and you can
  delete each downloaded format.
* Switch between the phone library and the server from the library menu.

To start a server in calibre desktop: Preferences → *Sharing over the net* → *Start server*.
Headless: `calibre-server --port 8080 /path/to/Calibre\ Library`.

## Requirements

* An Android Studio release that supports AGP 9.3 (check the AGP and Android Studio compatibility table), with JDK 17+.
* Android SDK 35 and SDK Build Tools 36 (installed by Android Studio on first sync).
* A phone or emulator running **Android 8.0 (API 26)** or newer.

## Build and run

1. In Android Studio, choose **File → Open…** and select this folder (`Calibredroid`).
2. Let Gradle sync. It downloads Gradle 9.9.4, AGP 9.3.0 (with its built-in Kotlin support), Kotlin 2.2.21 and the libraries, including NanoHTTPD 2.3.1.
3. Pick a device and press **Run**, or build from a terminal:

   ```bash
   ./gradlew assembleDebug
   ```

   The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

To run the unit tests, use:

```bash
./gradlew testDebugUnitTest
```

They cover:

* metadata readers
* search
* the library store and importer
* categories (the Tag browser)
* importing a calibre library (a real SQLite `metadata.db` with calibre's schema)
* the content server end to end (driven by the app's own calibre client), including
  categories, uploads, `/cdb/add-book`, KOReader sync and OPDS navigation
* virtual libraries, in the library, the server and the ViewModels
* HTTPS: certificate generation, storage and renewal, and pinned clients
* the web reader's page, files and saved positions; OPDS 2 and comic streaming
* full-text search: text extraction, the SQLite FTS index and the server's search
* EPUB editing: metadata and cover writing, table of contents, polish tools, renaming with link updates
* auth
* downloads
* the ViewModels

The web reader can also be tested in a real browser. This needs Node.js with the `playwright` package and its Chromium:

```bash
READER_BROWSER_TEST=$PWD/app/src/test/browser/reader-check.js ./gradlew testDebugUnitTest --tests '*ReaderTest*'
```

The Android-only code is covered by instrumented tests, which run on a connected device or a
running emulator:

```bash
./gradlew connectedDebugAndroidTest
```

They cover the Keystore password encryption and its migration, the "Open with"/"Share" URI
filter, full-text search on Android's own SQLite, the built-in server over HTTP and HTTPS,
and the share screen.

GitHub Actions ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)) runs the build, the
unit tests and Android lint on every push and pull request, and the instrumented tests on an
API 34 emulator. When a run fails, the cause is shown on the run's page.

## Code map

```
app/src/main/java/net/calibredroid/
├── MainActivity.kt              NavHost: library → book, browse, settings, share; "Open with" / "Share" intake
├── Navigation.kt                type-safe @Serializable destinations
├── AppContainer.kt              manual DI: local library, server, remote client
├── local/                       standalone library (plain Kotlin, no Android types)
│   ├── LocalLibrary.kt          index, files, covers, thumbnails, add/edit/delete
│   ├── LocalLibraryRepository.kt LibraryRepository for the phone library
│   ├── LocalBookImporter.kt     imports picked files, builds the summary message
│   ├── LibrarySearch.kt         calibre search syntax + sorting
│   ├── LibraryCategories.kt     Tag browser: authors, series, tags… with counts
│   ├── calibre/                 calibre library import: metadata.db reader + importer
│   ├── epub/                    EPUB editing: container read/write, OPF metadata, TOC, polish tools, editor operations
│   ├── fts/                     full-text search: text extraction (EPUB, MOBI PalmDOC, FB2…), FTS4 index, background indexer
│   ├── BookFormats.kt           extensions and MIME types
│   ├── ImageTools.kt            interface for JPEG scaling / PDF covers
│   └── metadata/                EPUB, FB2, MOBI/AZW3, file name readers
├── server/                      built-in content server (NanoHTTPD)
│   ├── ContentServer.kt         routing, /ajax, /get, /cdb/add-book, uploads, files
│   ├── ServerAuth.kt            Digest/Basic auth with nonces and bans
│   ├── KoSyncApi.kt             KOReader progress sync (/kosync)
│   ├── KoSyncStore.kt           stored reading positions
│   ├── HtmlIndex.kt             browser pages: books, browse, upload, full-text results
│   ├── ReaderPage.kt            the in-browser reader page (foliate-js in assets/reader/)
│   ├── OpdsFeed.kt              OPDS navigation and acquisition feeds, OpenSearch
│   ├── Opds2Feed.kt             OPDS 2 (JSON) feeds and Divina manifests
│   ├── ComicBook.kt             CBZ page lists (natural order, manga direction)
│   ├── SelfSignedCertificate.kt X.509 certificate generation (DER encoder, no extra library)
│   └── TlsIdentity.kt           the server's key and certificate, stored and renewed
├── platform/                    Android-specific parts
│   ├── ServerService.kt         foreground service hosting the server
│   ├── ServerController.kt      server state, phone addresses
│   ├── AndroidImageTools.kt     Bitmap/PdfRenderer implementation of ImageTools
│   ├── ImportSources.kt         content:// URIs (picked, opened with, shared) → import sources
│   ├── TreeCalibreLibrary.kt    a picked calibre library folder: SAF files + SQLite
│   ├── AndroidFtsDatabase.kt    SQLiteDatabase for the full-text index
│   └── ShareSettingsStore.kt    server port and login
├── data/                        repository interface, remote calibre client, downloads, settings
├── network/                     Retrofit API, Digest/Basic client auth, URLs, FileDownloader, certificate pins
└── ui/                          library, book, book editor, browse, full-text search, settings, share: <Name>Route + stateless <Name>Screen
app/src/main/assets/reader/      the web reader: reader.js/css and foliate-js (MIT; see NOTICE.txt)
app/src/test/                    JVM tests (fakes, no mocking library)
app/src/androidTest/             instrumented tests of the Android-only code (device or emulator)
```

## Architecture conventions

The project follows Google's Android architecture guidance and the Now in Android sample
where they fit an app of this size:

* **Adopted:**
  * a Route/Screen split with stateless, previewable screens
  * `StateFlow` UI state and `onAction` events
  * repositories behind interfaces, with the phone library and remote server being two implementations
  * type-safe navigation
  * test doubles instead of mocks
* **Not adopted:**
  * **Room.** The library index is a JSON file loaded into memory, like calibre's own
    in-memory cache, which is fast enough for thousands of books.
  * Hilt and a multi-module layout. These are worth revisiting if the app grows.

## Security notes

* **The built-in server is reachable by anyone on the same network** while it runs.
  * Set a password if you share the network, especially before allowing changes.
  * Stop the server when you are done; the notification shows that it is running.
* **Cleartext HTTP** is allowed because both servers usually run on a home network.
  Turn on HTTPS on the share screen to encrypt the connection; then Basic login is safe too.
  The certificate's private key stays in app storage (`files/tls/`).
* **Only the system's certificate authorities are trusted**, not user-installed ones. A remote
  server with a self-signed certificate is trusted by pinning it: the settings screen shows the
  certificate's fingerprint and offers "Trust and connect".
* **Passwords** (the calibre server login and the sharing login) are encrypted with AES-GCM
  using a key kept in the Android Keystore, so a copy of the app's files alone does not reveal
  them. Passwords saved in plain text by older versions are encrypted when first read. They are
  also left out of Android backups and device transfers, like the HTTPS private key.
* **Only `content://` documents are accepted** from other apps ("Open with", "Share"). A
  `file://` URI, or one from Calibredroid's own file provider, is ignored, so another app cannot
  make it import (and then share) one of its private files.

## Known limitations

* **No format conversion.** calibre's conversion engine is not ported.
* **The calibre import is one-way and one-off.** Books are copied in. Changes made in
  calibre later are not synced; importing again only adds new books. Custom columns, saved
  searches and virtual libraries are not imported.
* **Not ported from calibre's server:** multiple user accounts with per-library permissions
  (there is one optional login), and calibre's own web app (the server offers its own
  simpler pages and reader instead).
* **The web reader and full-text search skip PDF** (browsers show PDFs themselves) and
  CBR/CB7 comics; only CBZ comics are streamed page by page. Highlights and notes are
  not kept.
* **Remote downloads can be lost.** They run as long as the app process does. If Android
  kills the app in the background, a running download is lost. WorkManager would fix that.
* **No on-phone file access.** The phone library lives in app storage, so other apps
  can't see its files directly. Open a book from its page, or use the server.
* **The Android UI has no automated UI tests beyond a few screens.** CI builds the app,
  runs lint, the JVM tests and the instrumented tests on an emulator; most screens are
  only checked by hand.
* **The book editor is basic.** No syntax highlighting, search and replace across files,
  spell check or adding new files; the preview needs a WebView.

## Ideas for next steps

* Move downloads to WorkManager.
* Sending books from the app to a remote calibre server (`/cdb/add-book`, now served too).
* A built-in EPUB reader in the app (for example the Readium Kotlin toolkit).
* Full-text search of a remote calibre server (its `/fts/search`).

## License

Calibredroid is free software: you can redistribute it and/or modify it under the terms of
the GNU General Public License as published by the Free Software Foundation, version 3 of
the License, or (at your option) any later version. It is distributed in the hope that it
will be useful, but WITHOUT ANY WARRANTY. See [LICENSE](LICENSE) for the full text.

This is the same licence as [calibre](https://github.com/kovidgoyal/calibre), whose design,
search syntax and server API it follows. Bundled third-party code keeps its own licence:

* [foliate-js](https://github.com/johnfactotum/foliate-js), the web reader: MIT
  (`app/src/main/assets/reader/foliate/LICENSE`).
* [NanoHTTPD](https://github.com/NanoHttpd/nanohttpd), the HTTP server: BSD 3-Clause.
* OkHttp, Retrofit, Coil, kotlinx and AndroidX libraries: Apache 2.0.
