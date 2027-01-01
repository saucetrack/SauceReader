# SauceReader — fork notice and changes

SauceReader is a fork of **DropSauce** by HuzaifaKhalid1311
(https://github.com/HuzaifaKhalid1311/DropSauce), forked from upstream commit
`aacfdcb` (versionName 1.3.0, 2026-12-28).

DropSauce is free and open-source software under the **GNU General Public
License v3.0** (see `LICENSE`). SauceReader is distributed under the same
licence: you may copy, distribute and modify it, provided modified versions
stay under the GPL and their source is made available. Parts of the code come
from other projects under their own licences (Mihon/Tachiyomi, Apache 2.0;
LNReader, MIT; Kotatsu; libjxl; and others) — see the upstream README's
License section and `app/src/main/assets/licenses`.

SauceReader is not affiliated with or endorsed by the DropSauce project.
"DropSauce" is the upstream project's name; this fork uses its own name,
package id (`app.saucetrack.reader`) and icon so the two apps can be told
apart and installed side by side.

## Changes in this fork (2026-12-28, branch `saucereader`, version 0.1.0)

1. **Rebrand**: app name SauceReader, applicationId `app.saucetrack.reader`,
   versionName 0.1.0 / versionCode 1, new default launcher icon (droplet).
   Internal package names (`org.koitharu.kotatsu`) are unchanged. The About
   screen credits DropSauce upstream and links to it.
2. **SauceTrack tracker** (new): SauceTrack (sauce-track.vercel.app) added as
   a native tracking service (see point 7 for the full tracker list).
   Sign-in is pasting a full-scope API key created in SauceTrack Settings.
   Search/matching, linking, status (planning/current/repeating/completed/
   paused/dropped), 0–10 score, notes, chapter progress and unlink/delete are
   implemented against the SauceTrack `/api/v1` REST API.
3. **Self-update disabled**: upstream's GitHub-release updater pointed at the
   DropSauce repo; it is switched off until SauceReader has its own release
   repo, so this build can never offer/install DropSauce releases over itself.
4. **Google Drive sync disabled** (github flavour): Drive authorization is
   bound to package name + signing certificate registered in a Google Cloud
   project; upstream's registration does not cover this fork, so the entry
   point is hidden until our own OAuth registration exists.
5. **Build settings**: Gradle heap/workers reduced in `gradle.properties`
   so the project builds on a small VM.
6. **Comics only** (2026-12-29): SauceReader does not keep DropSauce's novel
   features. LNReader JS plugins are never loaded or installed
   (`LnPluginManager` returns no plugins and refuses install/load), novel
   (Tsundoku) extension sources are filtered out of Explore/search/catalog
   and cannot be installed from a store, the Explore Manga/Novels tabs and
   global-search novel scope are gone, EPUB files are no longer a supported
   import/library format (CBZ/ZIP/CBR/PDF comics remain), EPUB export and
   PDF-to-EPUB conversion are hidden, the manga/novel type filter chips are
   removed, trackers search manga only and the SauceTrack tracker uses its
   comics section only, and a legacy novel/EPUB library entry from a
   restored backup cannot open the text reader. Dormant upstream novel code
   (the `lnreader` and `reader/ui/epub` packages, EPUB parser/output, novel
   settings/strings) remains in the tree for now but has no reachable entry
   point; removing it wholesale is a later cleanup pass.

7. **Trackers** (2026-12-29, Comick restored 2027-01-01): SauceReader's
   trackers are SauceTracker, MangaUpdates, MyAnimeList and Comick. AniList,
   Kitsu, Shikimori and MangaBaka were removed — their packages, auth screens,
   icons, deep links and OAuth client registrations are deleted, and
   Mihon-backup restore maps only MyAnimeList and MangaUpdates entries
   (others are skipped). Comick uses its official OAuth Library API
   (library:read/write + offline_access, PKCE) with SauceReader's own public
   native client registration; upstream DropSauce's Comick code was restored
   and adapted. The
   MangaUpdates tracker is new: it signs in with the user's MangaUpdates
   username/password against api.mangaupdates.com, stores only the session
   token (never the password), and syncs list status, chapter progress and
   0–10 rating.

8. **Browse destination** (2026-12-29): a Browse item in the main bottom
   navigation (replacing Explore as the default; a stored Explore tab migrates
   to Browse) with Sources and Extensions tabs. Sources hosts the existing
   Explore sources list (pinned sources, language filter, Popular/Latest per
   source); Extensions wires into the existing extension catalog and extension
   stores screens. DropSauce's details auto-refresh is kept unchanged: opening
   a title loads it through `DetailsLoadUseCase`, which refreshes chapters from
   the source automatically (stored copy reused only when fetched within the
   last 12 hours) and feeds new chapters to the tracker.
9. **SauceTrack theme** (2026-12-29): a SauceTrack colour scheme matching
   sauce-track.vercel.app (background #0B1220, surface #13203A, lines #22365C,
   text #E8EEF9/#A8BAD6, primary #2F7BFF, accent #38BDF8) is the default, with
   dark mode on first run; all upstream colour schemes remain available in
   Appearance settings. Launcher icon uses the same navy/cyan.

10. **In-source browse chips** (2026-12-29): Popular | Latest | Filter | New
    chips at the front of a source's browse screen, followed by saved
    presets, modelled on Komikku's (komikku-app/komikku, Apache 2.0) saved
    search design — a named preset per source carrying query + filters +
    listing, applied/deleted in one tap (long-press deletes). No Komikku code
    was copied: the behaviour is implemented on DropSauce's existing
    FilterCoordinator/PersistableFilter persistence (per-source preferences),
    extended so presets now also store the search query. New appears only
    where a source supports a newest/added listing; Mihon extensions expose
    Popular/Latest endpoints only.

Everything else — comic reader, library, Mihon/Tsundoku comic extension
engine, local comic file support, backups, the MyAnimeList tracker — is upstream
DropSauce code, with thanks to its author and to the Kotatsu/Mihon
communities it builds on.
