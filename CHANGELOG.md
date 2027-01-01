# Changelog

## Unreleased

## 0.1.14.1 (2027-01-01)

- Source comments: tapping a notification or another chapter's link inside the comments panel now loads that comment section properly instead of a white screen, and Android back steps back to this chapter's comments before closing the panel. MangaDot's native comment section is now recognised too.

## 0.1.14 (2027-01-01)

- The big update: merge duplicate favourites into one entry (you confirm every merge), an Upcoming estimate for when the next chapter is likely, two-way tracker sync that only ever moves progress forward, and import your library from SauceTracker in the background with progress notifications.
- New Comick tracker alongside SauceTracker, MangaUpdates and MyAnimeList, with bulk tracking, auto-track and two-way sync.
- SauceTracker recommendations rail in Explore, a shareable Reading Recap image from your stats, and extension health shown in smart search.
- Source comments: a small bubble in the reader (only with the reader tools) opens the source site's own comment section in a side panel. Nothing is added at the end of chapters, and it can be turned off in Settings > Reading.
- Automatic chapter loads now back off when a source enforces a chapter limit, instead of burning through the limit; opening a chapter yourself always goes through.
- Automatic backups fall back to a folder you pick if the default location is unavailable, and exported backup files are now named saucereader_ instead of dropsauce_.
- Google sync has been removed; SauceTracker connect and tracking are unchanged, and the app now points at saucetracker.vercel.app.

## 0.1.13 (2026-12-30)

- Auto-track fixes: MangaUpdates/MyAnimeList scanning no longer stalls behind another tracker, exact matches with bracketed tracker notes (like "Book Eater (MKR)") now link automatically, and Track existing favourites now rescans Needs your pick with the improved matcher.

## 0.1.12 (2026-12-29)

- Chapter upload dates now appear on sources that only show them when logged out (like MangaGeko): when a refresh comes back dateless while you're signed in, the chapter list is fetched once more without your login cookies and only the dates are merged. You stay signed in, and it can be turned off per source in source settings.
- In-app update no longer gets stuck on the downloading screen: the APK downloads directly with real progress, resumes after an interruption, times out instead of spinning forever on a stalled connection, and any failure is shown with a retry and a Download from GitHub fallback.
- Fixed a crash when auto-track queueing finished after leaving the Services screen: confirmation messages are now dropped safely if the screen is gone.

## 0.1.11 (2026-12-29)

- Chapter upload dates: wrong-unit (seconds/micros/nanos) and future placeholder dates from multi-scanlator sources are normalized or hidden instead of showing a wrong date.
- Smart search chapter counts no longer sum every scanlator version: counts are unique chapters in the best scanlator stream, so ranking and display reflect the real chapter count.

## 0.1.9 (2026-12-29)

- Fixed the SauceTracker icon in auto-track settings showing as a grey square. Needs your pick now shows one row per comic with tracker names lined up for the trackers still missing it; tapping opens the multi-tracker sheet with saved candidates, and linked trackers clear from the row on Done.

## 0.1.8 (2026-12-29)

- Auto-track when added to favourites: opt in per tracker in Settings > Services > Tracking. Confident matches track in the background one at a time; ambiguous or unmatched comics wait in Needs your pick instead of being guessed. Removing from favourites never untracks. Enabling a tracker asks whether to also queue existing favourites, and Track existing favourites now does it any time later.

## 1.3.0 (2026-12-28)

### New
- App updates itself on Wi-Fi while you're not using it (settings > about to turn off, GitHub version only)
- Guided reading, which goes through a page bubble by bubble (reader menu, experimental, not for webtoon mode)
- Hold a speech bubble to zoom in on it (replaces long tap actions, settings > reader to turn off)
- Extensions update themselves in the background (optional on F-Droid: settings > extensions)
- Open manga and novel links in the app (tap or share the link, or paste it in search)
- Random button in favourites, which picks an unfinished title from the current tab (3-dot menu)
- Novel TTS can start from any sentence (tap the icon on the TTS controls, then the sentence)
- Blank page between chapters and page swipe friction (settings > reader)
- Web view, share page and crop pages buttons for the reader (settings > reader > reader dock)
- Option to use your device's font (settings > appearance)
- What's new page after every update

### Improved
- Discord status works through your Discord app, without signing in (settings > services, needs an up-to-date Discord app)
- Redesigned downloads page, with active and history tabs, a continue button for cancelled downloads and readable file names
- Redesigned extension pages, manager and stores, with select all and a language switcher
- Redesigned bookmarks, local storage and the chapters sheet
- Favourites and history have a manga/novel filter, and show status and chapters read in list layouts
- Option to remember filters after closing the app (settings > appearance)
- Better tablet and landscape layouts, with wide images filling both pages in two-page mode
- Faster and lighter all round: smoother scrolling in big libraries, and recent chapters reopen without waiting
- Autoscroll, TTS and guided reading controls can be collapsed (swipe them sideways)
- Novel plugins support chapter dates, site logins and more filters
- Alternative titles from extensions, shown in details and used in search
- Crop pages removes borders more reliably, black ones too
- Marking a title completed on a tracker sets chapters read to the total
- Full translations for all 22 languages

### Fixed
- App lock being skipped when quickly reopening the app or returning from recents
- Chapters loading forever on mobile data, or when your DNS over HTTPS provider is down
- Cloudflare checks being slow, failing for no reason or closing the app
- Downloads getting stuck on captchas (new solve button), or one failure stopping all the others
- Downloading the first few chapters saving the whole title
- Chapters asking you to refresh the manga after an extension update
- Broken extensions and novel plugins crashing the app
- "Add store" links on extension store websites not opening the app
- Novel reader crashing when selecting text, or opening files with # or % in the name
- Swiping in the feed triggering pull to refresh, and feed cards overlapping
- On-device badge showing on titles with nothing downloaded
- Other small bug fixes

## 1.2.3 (2026-12-08)

### New
- Turn a PDF into an EPUB to read it like a book, without pages
- Pick the title language for tracker results, defaulting to English
- Filter installed extensions by manga or novel
- Hold a favourite category tab to check that tab for new chapters
- Start over button in Link your library to cancel and reset a run

### Improved
- Faster app startup and lower background battery and CPU usage
- Faster reader page loading
- Faster library loading, downloads and backups
- Faster extension updates and catalog browsing
- Better novel formatting, with fewer unwanted jumps and your saved positions and highlights preserved
- Novel TTS button turns into a mini player with play, pause and skip
- Redesigned search, with live progress, instant source filtering and searching only favourites or history
- Redesigned theme switcher with Black built in, plus faster, smoother switching
- Lighter, smoother scrolling across favourites, history, feed and explore
- Feed has one category popup, a manga/novel filter and an on-device filter
- Bolder, sharper header font on top bars, details, stats and hero screens
- Better touch feedback across covers, menus and buttons
- Bottom bar blur fades out cleanly at the end of lists
- Static app icon set as the default for everyone
- F-Droid build explains why Google sync is GitHub-only

### Fixed
- SFW only mode still showing titles from Mixed extensions
- Reader and pages list getting stuck reloading on short chapters between long ones
- Bulk tracking sometimes picking an unrelated title over exact matches
- Tapping a distant category tab in favourites skipping the swipe animation
- Filter chips in the chapters list using the wrong colors
- Top bar icons in settings taking a moment to update when switching screens

## 1.2.2 (2026-12-02)

### Fixed
- Bulk linking a large library sometimes hitting tracker rate limits

## 1.2.1 (2026-12-02)

### New
- Link your whole library to a tracker in one go, instead of one title at a time
- Unlinking a tracker can also remove the title from your list on its website

### Improved
- Redesigned favourites, with pinned titles, category counts you can hide, filter chips and drag to move
- Redesigned the updates feed, with last updated time, source filters and clearing read entries
- Pop-up messages always show above the nav bar now, and you can swipe them down to dismiss
- Refreshed history to match favourites, with compact sections, a fold-all option and a simple date sort
- Migrating extensions keeps manga and novels apart, picks the match with most chapters and shows chapter differences
- Tracker search results show the type, year and chapter count, so the right one's easy to spot

### Fixed
- SFW only mode still showing titles from 18+ extensions in favourites, history, feed and suggestions
- Getting new chapter notifications way more often than the check frequency you picked
- Copy details on the crash popup copying nothing or crashing the app
- Covers blowing up for a moment when switching to a list layout
- The tracking sheet sometimes jumping to full screen when opened
- Other small bug fixes

## 1.2.0 (2026-11-27)

### New
- PDFs got a big upgrade: links work, you can search, select and highlight text, chapters come from the table of contents, and zoom stays sharp
- Track your reading on Comick
- Hold a suggestion in Explore to never see it again
- New Erza theme, a deep red
- Static app icon option, for launchers that glitch with the themed ones

### Improved
- Redesigned Explore, with a manga/novel switcher and a chips, grid or list layout
- Redesigned history, with sections you can fold away
- New scrollbar that's easier to grab
- Nicer option pickers in settings and the reader
- Searching a book's text shows the results right in the search popup
- The Expressive theme is now called Dynamic

### Fixed
- Newer Keiyoushi extensions like MangaFire failing on a manga's page
- Wrong tracker ratings and statuses after restoring a Mihon backup
- Opening a chapter sometimes opening the one next to it
- Black text and icons in the Dynamic theme on some phones
- The crash report popping up on every start
- Up to four suggestion notifications at once
- Other small bug fixes

## 1.1.5 (2026-11-20)

### New
- Pick your app icon: default, mono, or one that matches your theme (settings > appearance)
- Search several genres at once, and add your own genre chips
- Up to 6 sections in the bottom bar
- Show only manga or only novels in Explore (just hold the tab)
- Sleep timer for text to speech
- Retry all failed downloads in one go

### Improved
- PDFs open instantly, even huge ones, and don't take up extra space
- Genre search gives much better results, the same way Mihon does it
- Migrate any extension, not just broken ones, and choose where to look
- Alternatives finds a lot more matches
- Better on tablets and in landscape: chapters sit next to the details, and the continue button shows everywhere
- The favorite button is back to one simple tap

### Fixed
- Kotatsu backups restore properly from around 90 sources like MangaDex, Webtoons and Asura
- Deleting one chapter of an imported folder no longer deletes the whole thing
- Folders with both comics and EPUBs now import both
- Search suggestions are back
- Plenty of download, reader and other small fixes

## 1.1.4 (2026-11-15)

This is a small update you can skip: it is mainly there to get the app onto F-Droid, with some small UI changes.

### Improved
- Redesigned the display options menu and the reader options menu for manga and novels
- Two page layout options moved to settings > reader, and now on by default
- Backups now include pinned sources, extension settings, saved filters, novel plugin settings and every manga's reader mode

### Fixed
- Bookmarking a page again after removing its bookmark failing with an error
- Random crash when the app was reopened in the background
- Backups missing source settings and chapters, and restores stopping early on a damaged entry
- Backups no longer carry device-only settings like storage folders or the Discord login

## 1.1.3 (2026-11-13)

### New
- JPEG XL image support (fixes sources that use it, like Kagane)
- Quick add to default category button on the details page (hold it to change or disable)
- Option to split wide pages manually with a button instead of automatically (settings > reader > fit wide pages)
- Extensions per row option (settings > extensions)

### Improved
- Refreshed settings design with visual previews for theme, list layout, and reader mode
- Smooth fade transition when switching between light and dark theme
- Faster, lower-memory loading for AVIF and JPEG XL pages
- Pull to refresh in extensions now fully reloads the list
- Sort order and chapter sort menus are now submenus
- Smoother description expand and collapse animation on the details page
- Outlined popups

### Fixed
- Excluded genres showing up in suggestions
- OLED dark mode backgrounds
- EPUB dictionary popup not expanding or scrolling properly
- Other small bug fixes
