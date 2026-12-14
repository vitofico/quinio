# Reading statistics

**More → Reading statistics** in the library (also the chart button on the insights
screen) is the app's one statistics screen. It shows how long, when and how fast
someone reads, from sessions recorded on this device, and a **Your library** card
with the figures Quinio's server counts. Settings has **Record reading statistics**,
on by default; turning it off stops new sessions and offers to clear the stored
ones. By default these sessions are kept on the device and in the phone's own
Android backup.

## Sync reading activity

Sign in to the same Quinio account on both devices and enable **Sync reading
activity** in Android's **Reading statistics** and Web's **Discover**. Each
device keeps recording locally and shares sessions recorded for that account
after you enable sync there. Older guest sessions remain on the phone until selected
separately in Settings → Preview local reading data. That preview shows their count
and destination, independently of passages and progress, and preserves their original
dates and reading times. Recorded time
and pace are separate from the AI reader profile and never go to the AI provider.

Turning sync off stops uploads and hides activity from other devices on this
device. Data already synced stays in the Quinio account. While sync is on,
**Clear statistics** on the statistics screen clears the account's activity and
its synced copies as the devices reconnect. The control in Android Settings
clears this phone's own recordings. Selectively removed account sessions are also
removed from the matching device recordings during sync, so they cannot be uploaded again.

## Library figures

The **Your library** card comes from the server's `GET /library/v1/stats`: how many
books the library holds, how many are finished, being read and abandoned, the top
authors and the top themes from AI insights. The server counts every book in the
library and the progress synced from every device, so it needs no recorded sessions
and still shows with recording off. Its finished count therefore replaces the
device's own **Books finished** tile while it is there; when the server can't be
reached the card says why with a retry, and the tile counts the books finished on
this device instead, even before any session is recorded. Without a Quinio server
set up (offline only, or a catalog-only account) the card is left out and nothing
is fetched. The last figures received are kept in memory for the life of the app,
with the account they belong to, and shown at once on reopening while fresh ones
load; another account never sees them, and signing out drops them.

## What a session is

The reader keeps a clock while the book is in the foreground. It starts on open
and on return to the app, and stops when the app goes to the background, the
screen turns off or the book closes. With no page turn or scroll for 3 minutes
the session ends a short grace after the last activity: the reader's median gap
between page turns in that session, at least 30 seconds. The next page turn
starts a new session. Sessions shorter than 30 seconds are dropped. Durations
come from a clock that only moves forward, so changing the device time cannot
stretch a session; the wall clock only dates its start.

Only forward page turns and scrolls made by the reader count as reading: a
position change within 5 seconds of a swipe, tap or scroll, of at most about
ten positions. Returning to a saved place, jumping to a highlight and anything
else that moves the book without a gesture are not credited, and neither is the
2 seconds after such a jump. Links are mostly not credited: a link is a tap
too, so one that lands within about ten positions of the page counts as
reading, while a longer jump only moves the baseline. Time spent still counts.

Recording is in memory while reading; the row is written once, when the session
ends, on a background scope. The reader never reads the table back.

## Speed

Speed is in words per minute. Each book's words are counted once per device on
a background thread when it is first opened, and cached by book. Words read in a
session is the share of the book read times its words, so it assumes an even
word density across the book. Chinese and Japanese characters count one word
each. A book's position can move in lumps (some books report a new one only at
each chapter), so a session may gain no words or a whole chapter; speed is
therefore the total over all sessions, and only sessions without a word count
are left out. A book whose total is above 1,500 words per minute was skimmed and
counts for time but not for speed.
A speed is shown only after 5 minutes and 500 words of backing. A book's time
left uses its own pace after 10 minutes of reading, otherwise the overall pace.

## Storage

Rows live in the local Room tables `reading_sessions` and `book_word_counts`
(database version 19). Sessions are keyed by the book's content hash and keep a
title and author snapshot, so removing a book from the library keeps its
history. Each row stores UTC instants and the device's UTC offset at the start,
so a session stays in the local hour and day it was read even after travel or
a clock change. The tables are part of the app's data in the phone's own
Android backup; the backup rules leave out Calibre credentials. Synced rows
store only a session ID, book key, title, start time, offset, duration and
estimated word count.

## Reader sweep: recovery and format uncertainty

A foreground session checkpoints a bounded private draft once per minute. Recovery
finalizes only the last checkpoint, never the time while the process was away, and
matches book/start/account before inserting so reopening cannot count it twice.
Normal session completion replaces the draft with the final closed session; only
closed database rows participate in activity sharing. Recording opt-out invalidates
pending checkpoint writes and clears old drafts. The reader pins statistics to the
account that opened it.

Displayed speed uses **text units per minute**, where a unit is a word or an individual
Chinese/Japanese character. Mixed-script totals are therefore not presented as a
universal words-per-minute comparison. Completion estimates require this edition's
own minimum reading history; another book's overall speed is no longer borrowed.
Per-section density calibration remains future work, so illustrations and coarse
position updates are stated sources of uncertainty rather than hidden assumptions.

## Ratings and estimated enjoyment

Open book details to give a book one to five stars, change your vote or clear
it. You can also rate it when you finish reading. The optional question hides
the estimate so you can choose independently. Turn the question off or back
on from **Reading statistics** on Android or **Discover** on the web.

Your own stars take precedence. **Engagement** measures your reading pattern
on a scale of 0–100. **Estimated enjoyment** is a separate prediction on a
one-to-five scale. Confidence indicates the amount of evidence available.
A high value cannot establish how you actually felt about a book.

### How the estimate works

Quinio can use existing sessions for books still in your library. It looks for
at least ten minutes across two or more sessions of at least a minute each.
One sitting can suffice for a finished book. Historical or synced sessions
can lack page-turn data. A book without sufficient evidence stays unrated
unless you give it stars yourself.

The initial weights are returns (25%), share of active reading time (20%),
session duration (15%), continuity (15%), completion (10%), relative speed
(5%), highlight density (5%) and possible rereading (5%). Only the first
four contribute to engagement. The other signals help estimate enjoyment.
Ordinary forward reading beyond one book length suggests rereading. A jump
to the end does not. Speed can give a small bonus. Reading slowly carries
no penalty. Days without reading any book do not break continuity. Manuals
and reference works omit completion, returns, share, continuity and pace.

Where data allows, comparisons reflect personal habits by genre, language,
difficulty and length. Subjects supply a broad genre. Sentence length and
the share of longer words in short local samples provide a rough difficulty
band, with genre as a fallback. Samples are discarded. Technical vocabulary,
translations, poetry and unusual layouts can make these estimates unreliable.

The model adapts with other books that have both usable sessions and manual
ratings. From six it adjusts the overall level, from twenty it adapts the
influence of individual signals, and from fifty it can adjust for a genre
with at least five examples. Each prediction excludes the target's own
vote. These thresholds are heuristics. Scores can differ between devices
with different local history, edition metadata or reading samples.

### Suggestions and sharing

The Android reading queue and the web Discover page can suggest unread books
from the same author or on a shared subject. A rating of four or five stars,
or a strong estimate with sufficient evidence when no rating exists, can
supply a starting point. On Android these matches also help order existing
library recommendations. Local ranking works offline.

**Sync my ratings** is off by default. Enable it on each device to share
existing and future manual ratings separately from reading activity. The
server stores the book key, stars and last update time. Clearing a vote
sends an empty rating with a timestamp to prevent older copies from bringing
it back. The latest edit wins. At equal timestamps a clear takes precedence,
then the higher vote. A device can retry offline changes on reconnection.
Disabling sync leaves previously sent ratings on the server. To remove a
synced vote, clear it with sync enabled and let the change sync.

With AI enabled, generating a reader profile can include synced stars for
books already selected for the request. Rating a book does not itself call
the model. The rating feature sends no reading sessions, excerpts, inferred
scores or confidence values to the AI provider. The sync endpoint requires
the server progress branch at revision `progress_014` or later.
