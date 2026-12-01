# Start

Open Playlists. Add an Xtream login, an M3U URL, an M3U file, or a Stalker portal (address and MAC). Xtream and Stalker bring their own guide. An M3U that names its guide brings it too; otherwise add its guide URL. A whole Xtream panel link pasted as the server fills in the login.

Xtream logins can list backup servers, one per line; the app tries each until one answers. Films and episodes left half watched appear under More, Continue watching, and resume where they were left.


Playlists refresh when the app starts and every three hours while it runs.

# Main screen

Search is at the top. It searches every group in the section; exact names come first. Voice, next to it, fills it by speech. Back clears it.

Below: Live TV, Movies, Series. Then Playlists, On now, Guide search, Guide, Recordings, More.

Groups are on the left, the list on the right. Both have headings. Picking a group moves you to the list.

Number keys on a remote or keyboard jump to that channel number.

# More

Previous channel, Continue watching, Recently watched, Go to channel number, Refresh playlists, Refresh guide, Account, Settings, Check for updates, Help. Report an issue on GitHub asks for a title and a description, then opens the GitHub new issue page with both filled in and the app version added. Sign in and press Create.

Favourite lists, in More, are named lists of channels, up to 50 lists of 2000 channels each, separate from the plain favourites. A channel’s actions add it to a list. Inside a list, move channels up or down or remove them. A channel that disappears from its playlist stays in the list, marked not available, until it returns or you relink it to another channel. Export list writes a list to a file without stream addresses or logins; Import list reads one back and matches its channels to yours by name and guide, keeping the ones it cannot match.

# Items

Activate to play. A series opens its episodes.

Actions menu: favourite, details, guide, record or stop recording, download. Without TalkBack: long-press, or the Menu key.

# Guide

Guide by time, on the main screen, lists what is on at a date and time you type, across all channels or favourites only. A programme row there can schedule a recording or set a reminder, like On now.

On now lists everything airing. A channel's guide plays past programmes marked catch-up, and schedules future ones. Guide search finds upcoming programmes.

A programme that has not started has Remind me in its actions: a notification comes 5 minutes before it starts. More, Reminders lists them; pick one to cancel it.

A programme’s actions include Add to calendar: it opens your calendar app with the title, channel and times filled in.

Assign Programme Guide, in a live channel’s actions, lets you choose the guide channel for that channel. Search by name or guide ID and pick one, or choose Use Automatic Matching to remove the choice. The choice is saved for that playlist and applies to programme labels, guide views, searches and scheduled recordings. If the chosen guide disappears after a refresh, the channel has no programmes until you pick another or restore automatic matching.

Saved programme searches, in More, store up to 30 title or description searches over all channels, one channel, or the channels of a named favourite list. They run again after every guide import, over the next 14 days, and new matches bring a notification; a match is announced only once. Open a search to see its matches, and set a reminder or schedule a recording from a match.

# Player

Buttons: Pause, seek and Time on seekable media, Mute, Audio, Subtitles, Record, Cast, Full screen, Close. Keys: play/pause, A for audio, S for subtitles, F for full screen.

Full screen hides the buttons. Tap, Back, OK or F brings them back.

Audio description is picked when a channel has it. A track you pick is remembered per channel.

Subtitles show under the video and are spoken, unless Speak subtitles is off in Settings.

When the programme changes, the player says what is on now. Settings, Announcements sets how much the player says.

A live stream that drops reconnects by itself.

One provider stream per device. Watching, casting and recording the same live TS stream share it; a different stream is refused until it stops. External player handoff is unavailable because connections from another app cannot be limited.

An episode has Previous episode and Next episode buttons; the media next and previous keys and Ctrl+Page Up or Page Down do the same. With Play the next episode automatically on in Settings, the next episode starts 10 seconds after one ends; Play now starts it at once, Cancel stops it.

Subtitles, Subtitle file loads an SRT or WebVTT file. Subtitle timing moves subtitles later with a positive number of milliseconds, or earlier with a negative one (loaded files only). Reset sets 0.

Mute turns the sound off and keeps it off across channels and reconnects until you unmute. On movies, episodes, catch-up and recordings there are also Back and Forward buttons (10 seconds or 1 minute) and a Time button that says elapsed, total and remaining. Live has no seek buttons.

Cast also finds DLNA and UPnP renderers, Sonos speakers, Roku players and Kodi on your network, listed after Chromecast with their type. Choose one and the device plays the stream itself, so the phone lets go of its connection. Pause works on the device; Cast again stops casting and playback returns to the phone. Roku plays HLS and MP4 only, not MPEG-TS. Kodi must allow remote control over HTTP. Your phone and the device must be on the same network.

# Recordings

A programme’s actions also offer Record Daily, Record Weekly and Record Series. Daily records the same programme at the same time on later days, Weekly on the same weekday, and Series records every future airing of the same title on that channel found in the guide. An airing already scheduled, recording now, or recorded before is not scheduled again.

Each playlist has a recording limit in Playlists: the most recordings of that account at once, from 0 to 64. 0 is no limit. The app checks the limit when you schedule a recording and again when a recording starts.

Saved to Movies/AccessibleIPTV. Recordings in progress are listed first; activate one to stop it.

Scheduled recordings run 2 minutes past the end and survive a restart. Change the minutes before and after in Settings.

A catch-up download that ends early is fetched again.

HLS requests run one at a time. Downloads need the stream to themselves.

In Recordings, a saved recording’s actions rename its title (the file itself is not changed), add it to the playback queue, or move it to the trash. Search recordings and Sort by order the list by date, title or size. Show deleted lists the trash: restore a recording there, or delete it for good, which asks first. Playback queue plays queued recordings one after another from the start; Stop after current recording lets the current one finish, and playing anything else by hand ends the queue. Save queue stores the queue under a name; up to 30 queues can be saved. Load saved queue replaces the current queue with a saved one, and Delete saved queue removes a saved queue after asking.

Recording and downloading need at least 256 MB free where recordings are saved. When there is not enough, the app refuses and says how much is free.

# Settings

Export settings saves playlists, logins, favourites and options to a file. Import settings loads one, on this device or another.

# Updates

The app checks for a new version once a day. More, Check for updates checks now. Android asks you to confirm every install.
