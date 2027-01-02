# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Versions are
the app's `versionName`; the `versionCode` Google Play sees is derived from the commit count
(see `app/build.gradle.kts`) and is not a version.

## [Unreleased]

## [3.5.1] - 2027-01-02

### Fixed

- Inbox: a reply sent again after a lost connection no longer arrives twice.
- Inbox: the reason a reply failed stays on the screen.
- Message alerts go away when you sign out.
- Phone numbers: one-time passcodes and the A2P registration wait for each other when an answer is lost.
- HQ by voice: a change whose answer was lost no longer shows as failed.
- Errors and workflow steps say more clearly what happened.

### Detail

Google Play showed the notes above; this is what they cover.

#### Changed

- Components: Sentry 8.68.0 to 8.69.0, AndroidX Core 1.19.1 to 1.20.0 and AndroidX Fragment 1.9.1 to
  1.9.2.
- Contracts: the error catalog has 27 more codes, in English and French: 19 for hosted mail (drafts,
  files, recipients and sending), four for a carrier registration (already submitted, not confirmed
  yet, filed but not updated here, and one the connected carrier account has no records of), two for
  a message that is still being sent or may have been sent already, and one each for a phone that
  cannot be called with a code and a Linear connection that was changed meanwhile. Until now they
  read as the general message.
- Three errors say what to do next: when no usable provider or phone number is there, when no account
  or number can send the message, and when the code for a phone is wrong (the code can come by call
  too, so the message no longer names a text).
- A workflow step that was not sent because of the do-not-contact list says so in a full sentence (it
  said "DNC"), and so does an email that was not sent because that list could not be checked.

#### Fixed

- Inbox: a message whose answer was lost is looked for in the thread. If it is there, it is not shown
  as failed, and it is no longer in the box to be sent again, nor put back from its saved draft. If
  it is not, sending it again within ten minutes carries the same key, so the server can tell that it
  is the same message.
- Inbox: reading a thread again no longer hides why a reply failed.
- Phone numbers: one-time passcodes and the A2P 10DLC registration wait for each other. While the
  answer about one of them is missing, neither is offered again: after a change of the passcodes until
  a reload shows how it ended, after a registration for as long as the screen is open. A reload that
  reads "off" after turning the passcodes on is no longer taken as the answer, because the change may
  still be on its way.
- Signing out, deleting the account and the next sign-in take the message alerts out of the
  notification shade, and a message that arrives during a sign-out is not shown after it. Where the
  phone hides sensitive content on its lock screen, a message alert has the neutral title there
  instead of the contact's name.
- HQ by voice: a proposed change whose Confirm got no answer stays open instead of being shown as
  "could not be made", because it may have been made; the next tap says it was handled. A change the
  voice resolved meanwhile shows what became of it, and a Cancel that failed says so.

## [3.5.0] - 2026-12-26

### Fixed

- A call you place now ends for the other phone too, even when your connection drops.
- With the microphone refused, a call goes on and says how to allow it.
- Meetings: rejoin from the meeting's own screen.
- The call log shows new calls when you come back to it.
- Desk: a reply sent again no longer arrives twice.
- Phone numbers and billing show the current state, also after a lost answer.
- A very large photo no longer closes the app.

### Detail

Google Play showed the notes above; this is what they cover.

#### Changed

- Components: LiveKit 2.31.0 to 2.32.0, Sentry 8.66.0 to 8.68.0 (its Gradle plugin 6.28.0 to
  6.29.0), Firebase Messaging 26.0.2 to 26.0.3, the Compose BOM 2026.11.01 to 2026.12.00, and the
  Gradle wrapper 9.9.3 to 9.9.4 (#223, #224).
- Contracts: the error catalog has the six codes for hosted mail, in English and French, and the
  persona options have the Claudia voice (#216, #228).
- No file of the app leaves the device by backup or by a transfer to another phone, on Android 12
  and higher too (#227).

#### Fixed

- A contact's dossier no longer lists the contact's tags and an internal id among the research
  results. A contact with only tags or caller data says there is no dossier, and has nothing to
  clear.
- A placed call that loses its connection for good is ended at the carrier at once. Until now the
  other phone could stay on the call until you pressed Hang up or left the screen (#245). If your
  phone is offline at that moment, the request goes out again by itself when the connection is back
  within ten minutes and the app is still running, up to three times. Those repeats belong to the
  session that placed the call, and end with it. The request also goes out again when you press
  Hang up, close the call or leave the screen.
- Hanging up the second and later calls placed without leaving the dialler ends them at the carrier
  too. Until now only the first was, so the other phone could go on ringing, or the call go on
  being billed, until the service timed it out (#233).
- A call hung up while it was still being placed or joined no longer makes the next call vanish
  from the screen while the other phone rings (#234).
- A call that comes in while you are on a call you placed no longer cuts the system's side of that
  call, and can no longer be answered into a second room with the same microphone. It goes to the
  service's own fallback, as a second incoming call already did (#229).
- The call log is read again when you pull it down and when you come back to it, so a call that
  came or ended meanwhile is there. The calls already shown stay while it is read, and stay if it
  cannot be read; the screen then says so and offers Try again.
- A caller that sent no number reads as "No caller ID" on the overview, in the call log and on the
  call's screen, not as the service's own description of such a call or the carrier's word for a
  withheld number, such as "anonymous", and the dialler no longer offers to call it back.
- A call's transcript that could not be loaded can be tried again on the call's screen. It showed
  only the reason.
- "Show transcript" is there only for a call that has a transcript, or one still in progress. For a
  missed call it could only answer that there is none.
- A placed call the other side has hung up, or that failed to connect, gives the audio back at
  once instead of when its screen is closed. An answered call whose room closes on its own is over
  at once too, so it no longer keeps later calls from ringing.
- A call hung up before the system had set up its side of it no longer leaves a call open in the
  system, which kept District HQ voice unavailable until the app was closed, or ended the next
  call's.
- Leaving the dialler while a call is being placed, or a placed call the app could not join, ends the
  call at the carrier. The other phone used to go on ringing.
- A phone call that connects while the microphone is refused goes on, and says that the microphone is
  off and how to allow it, or to try again when it is allowed already. The microphone then comes on
  in the same call. It used to close the app, or to look like a normal call the other person heard
  only as silence. The microphone button no longer says on when the microphone is not. In an answered
  call the message stays until Android lets the call use the microphone, and each return to the app
  tries again.
- A microphone or camera that cannot be turned on in a meeting no longer closes the app: you stay in
  the meeting and can try again. Pressing the camera button twice quickly turns it on and off again
  instead of leaving it on. A persona preview whose microphone cannot be turned on ends and says it
  could not be started (#246).
- Pressing mute twice quickly in a phone call mutes it and turns the microphone on again. Both
  presses could ask for the same thing, which left the call muted (#247).
- Taking over a call by voice no longer says you are on the call when your microphone could not be
  turned on. A message says so, and you are put back to listening if the call is still going (#248).
- Meetings: "Rejoin" on a listed meeting reads the list first and joins only while that meeting is
  still running, so it no longer starts a second one under the name of a meeting that has ended.
  The list is also read again when you come back to it. Two quick presses open one room.
- A meeting that ends without your leaving it (you were removed, it was closed, or you joined on
  another device) says you were disconnected, instead of that you left. The microphone, camera and
  speaker buttons turn off, and "Nobody else here yet" is said only while you are in the room.
- A meeting you were disconnected from, or could not join, offers "Rejoin" on its own screen. Until
  now the only way back was to leave it and find it again in the list.
- The record of a finished meeting without minutes says that none were saved, as its row does. It
  said that they are written when the meeting ends.
- A finished call, meeting, supervised call or District HQ voice session gives back the memory and
  audio threads it used. Until now each one kept them until the app was closed (#230).
- Attaching a very large photo, or picking one as a logo or for the booking page, says it is too
  large instead of running the app out of memory: only as much of the file is read as the 5 MB
  rule needs (#235).
- Renaming a contact changes the name alone. The other values went out with it, as old as when the
  contact was opened, and could replace newer ones, such as the summary of a call just ended.
- Scheduling: an action the service does not know is reported as a fault in the app again. The check
  read the general code beside the answer's name, so it never matched.
- A refused account change or number filing that comes without a sentence says what the screen knows
  about it, instead of "Something went wrong. Please try again."
- An error on the devices list, when a device or all of them are signed out, and when the scheduling
  dashboard is opened shows its sentence in English instead of a code such as `rate_limited`.
- Phone numbers: after a release got no clear answer, closing the number and opening it again
  offered Release a second time. It stays off now, for that number only, until you leave the Phone
  numbers screen. A released number leaves the list at once and cannot be released again. After a
  release without a clear answer the list is read again, and a Reload button above it reads it
  once more.
- Studio, Persona: the preview can be run again after it is stopped or its dialog is closed.
  Until now every later preview joined, was ended at once and stayed on "Connecting", and each
  try used a preview session (#231).
- A Desk reply or ticket sent again after its answer was lost no longer arrives twice: the same
  words keep the idempotency key of their first try. Changed words, and the next reply or ticket
  after one that went through, still get their own, and so does a ticket written after the
  new-ticket dialog was closed. That dialog now stays open until its ticket is answered.
- A Desk reply that was sent but cannot be shown, because the conversation could not be read
  again, now says so, with a Reload that reads the conversation and sends nothing.
- A Desk reply whose answer was lost is looked for in the thread. If it is there, it was sent, and it
  is no longer left in the box to be sent twice. The same words written again more than ten minutes
  after they left the box are a new reply; the service took them for the old one, and they were never
  posted.
- Stopping a persona preview while it is still joining waits for the media library's own join to
  end before what it uses is freed.
- After an A2P 10DLC or toll-free verification filing goes through, its form clears, as the
  SIP trunk and registration forms already do, so the same once-only filing cannot be sent
  again from the screen (#232).
- Settings, Members: a new workspace name shows on the overview, in the workspace menu and in the
  widget at once. It showed only after the overview was read again.
- Workflows: when the answer to pausing or resuming the campaign, or to a workflow's switch, is
  lost, the app reads what it changed again instead of leaving the old value there as if nothing
  had happened. The failure stays until a later read, because the service may still be at work;
  coming back to the app reads once more. Nothing is sent again by itself.
- Workflows: a read asked for before a change no longer undoes it. A run history whose first page
  could not be read can be tried again, and a run written while the history is being read is no
  longer listed twice.
- Billing: a subscription's price names no period. A plan paid by the year read as "/ month".
- Billing: a viewer sees the plan without a red failure under it. The subscriptions and invoices
  are not a viewer's to read, and that is left out rather than shown as something that failed.
- Billing: when the service answers with the subscriptions and invoices of another workspace on
  the account, the screen says so, and this workspace's minutes are no longer measured against
  that plan.
- Billing: a monthly spending cap on overage is shown, and that calls are declined once it is
  reached. The app read both and said nothing.
- Billing: a subscription whose payment did not go through says so. It showed only the date it
  renews on.
- Phone numbers: a release's warnings each sit on their own line under the first one, as on Apple.
- Phone numbers: when the answer to a filing or another one-time carrier action is lost, only that
  one is held back, not every form on the tab. "Reload" beside it reads the current state again and
  gives the action back; where no list shows the result, and for a filing that still reads as a
  draft, it stays held while the screen is open.

## [3.4.0] - 2026-12-11

### Added

- Talk to District HQ by voice.
- Finish setting up your workspace in the app.
- Turn two-step verification on or off, and delete your account, in the app.
- A home-screen widget, At a glance: unread messages and the last 7 days of calls.
- Offline, the first screens show what they last loaded, up to 7 days old.

### Changed

- The app's components are updated.

### Fixed

- Signing out is final, even while the app is refreshing your sign-in.

### Security

- Answering a call from its notification is now more secure.

### Detail

Google Play showed the notes above; this is what they cover.

#### Added

- Two-step verification settings, as in the iOS app. Account, Security, Two-step verification
  says whether it is on, since when and how many recovery codes are left, and turns it on and
  off after you confirm it is you again (a fresh sign-in with Google, Microsoft or Apple, or your
  password and authenticator code). Turning it on shows a QR code and a key to copy, asks for
  the authenticator's code, and shows the recovery codes once; new codes come from turning it
  off and on again. The key and the codes are kept off screenshots and the app switcher, and a
  copy of them is cleared from the clipboard after two minutes.
- District HQ by voice, as on iPhone: Talk to HQ above the console, a notice that says where the
  voice is processed before the microphone is asked for or opened, an open microphone with Mute or
  Hold to talk (held with a finger, or with Space or Enter), the transcript, HQ's proposals with
  Confirm and Cancel, and the member's own voice settings. A session that never went live is
  discarded and one that did is ended, so only the minutes used are counted; a phone call, a
  District call ringing, another app taking the audio, leaving HQ or the app going to the
  background ends it.
- Account deletion in the app, as in the iOS app. Account, Delete account says what is deleted
  (your profile, your settings and the workspaces you own, whose subscriptions are cancelled at
  once) and what is kept (workspaces you belong to but do not own). You confirm it is you again,
  type your account's email address, and tap Delete my account; nothing is deleted before that
  last tap. If the account could not be deleted the screen says so and why, and if the app
  cannot tell, it says that too. Afterwards the sign-in screen says the account was deleted,
  and whether support data held by a provider is still being erased. The row no longer opens
  the deletion page in the browser.
- The setup wizard in the app, as in the iOS app. "Finish setting up" on the overview opens the
  six setup steps here, not in the browser, at the first one still to do: your business (with a
  draft read from its website), your number, your receptionist, what callers should know, how
  calls are answered, and a test call with a forwarding check. Steps only the web can finish open
  in a Custom Tab, and the wizard reads its state on return. Only the workspace's owner can do
  setup. English and French.
- Contracts: the setup wizard's fixtures (the facts PATCH, the website lookup and its refusal,
  the test call, the forwarding check and its start, and the integrations read) are decoded and
  leave `NOT_ON_ANDROID`.
- A home-screen widget, At a glance, as in the iOS app: the selected workspace's name, its unread
  messages and its calls in the last 7 days. It makes no request of its own; the app updates it
  from the reads it already makes, and tapping it opens the app.
- Works offline, read-only, as in the iOS app: when the service cannot be reached, the workspace
  list, the Overview, the Inbox, the call log and the contacts show the copy they last loaded,
  under a banner that says when it was saved, if it is at most seven days old; an older copy is
  not shown, and the screen says it cannot reach the service. An answer from the service is never
  covered over, and nothing is written offline. The saved copies belong to one account: another
  account never sees them, every sign-in starts from none, and a newer copy is told from an older
  one by its order, not the clock.
- Contracts: the server's two HQ voice session endings (`district-hq-voice-end.json`, the
  member's Stop, and `district-hq-voice-discard.json`, a session that never started), decoded by
  HQ by voice (above) with the other HQ voice fixtures, which leave `NOT_ON_ANDROID`.

#### Changed

- Components: LiveKit 2.30.0 to 2.31.0, Sentry 8.63.0 to 8.66.0 (its Gradle plugin 6.26.0 to
  6.28.0), Firebase Messaging 26.0.1 to 26.0.2, kotlinx-serialization 1.12.0 to 1.13.0 and the
  Compose BOM 2026.09.00 to 2026.11.01; the build compiles against Android 37.1, and the Gradle
  wrapper is 9.9.0 to 9.9.3.
- HQ voice bar: Hold to talk, Mute and End voice share one button treatment and one height, and
  grow together when a French label or a large font wraps.
- Contracts: the app's copies of the server's contracts are current. The error catalog has the
  server's new and reworded codes in English and French (the contact email codes, the two bridge
  refusals, `registration_on_own_account`, `tfv_filed_by_distronode`,
  `member_phone_business_number` and `assurance_config_stale`), and the persona options and
  Voice Studio fixtures are updated.
- French: the strings changed since the 3.3.1 sign-off and the 30 remaining draft strings are
  reviewed, and `i18n/fr-CA/signoff.json` signs them off for this release.

#### Fixed

- Signing out is final even while the app is refreshing your sign-in: a refresh that finishes
  afterwards no longer signs you back in or saves anything for an account that has gone.

#### Security

- An incoming call is answered only from its own ringing notification: the notification's
  Answer action carries a single-use token for that call, and any other request to answer only
  brings the ringing screen forward.

## [3.3.1] - 2026-11-15

### Fixed

- A PDF or other file sent in a conversation shows as a tile with its name and opens in your
  browser, instead of "Image unavailable".
- The Live calls screen lists every call in progress, not only the newest 100, and listening to
  or taking over a call no longer stops when newer calls arrive.
- TalkBack reads and announces more in the Inbox, Live calls and the dialler, and the
  dialler's country rows are easier to tap.

### Changed

- The app's components are updated.

### Detail

Google Play showed the notes above; this is what they cover.

- Components: LiveKit 2.29.1 to 2.30.0 and Sentry 8.61.1 to 8.63.0 (its Gradle plugin 6.24.0 to
  6.26.0), and the Gradle wrapper 9.8.2 to 9.9.0.
- Contracts: the error catalog's Microsoft Marketplace codes and `marketplace_cancel_refused`,
  in English and French, as the server sends them.
- Contracts: `district-calls-outbound.json` carries the dialer's three real skip reasons, and
  `district-campaign-settings.json` is new (in `NOT_ON_ANDROID`: neither route is called here).
- Contracts: the server's 20 new fixtures (for features this app does not have, recorded in
  `NOT_ON_ANDROID`), and the error and wire catalogs regenerated: three error codes for
  re-authentication and account deletion, four number registration categories.
- Contracts: the server's two HQ voice session endings (`district-hq-voice-end.json`, the
  member's Stop, and `district-hq-voice-discard.json`, a session that never started), also in
  `NOT_ON_ANDROID`: HQ by voice is not on Android.
- Contracts: the server's call handling, email identity, two-factor status, sending domain,
  settings calendar disconnect and agent picture library fixtures. Call handling is decoded;
  the other nine are in `NOT_ON_ANDROID`. The timeline fixtures now carry each attachment's
  type and file name, which the timeline decodes.
- Threads: a PDF or other file attached to a message shows as a tile with its file name and
  opens in the browser, instead of being downloaded whole for a thumbnail and then shown as
  "Image unavailable".
- Live calls: a busy workspace's calls past the newest 100 are listed, and listening to or taking
  over one of them no longer ends when newer calls push it down the list.
- TalkBack: the unread count, the assign picker, the reply channel and template choices, the
  Messenger and Instagram reply window, the live call cards and the dialler's country list read
  what they show and announce what changes; country rows are a full 48dp touch target.

## [3.3.0] - 2026-11-06

### Added

- Live calls: listen in, send your receptionist a note, or take the call over, with the screen
  off at your ear.
- Reply by Messenger, Instagram or WhatsApp.
- WhatsApp templates once its 24-hour window closes, and the Messenger and Instagram reply
  window.
- Assign conversations, and filter to yours.
- A country button on the dialler.

### Changed

- French matches the web dashboard, skipped workflow steps say why, and the app's components
  are updated.

### Fixed

- Read or handled messages show their status.

## [3.1.0] - 2026-10-25

### Added

- Declining an incoming call now tells your AI attendant: once everyone the call rang has
  declined, it takes a message right away instead of keeping the caller waiting.
- Message notifications show the sender's name when the contact has one.
- Urgent messages, and messages from your VIP contacts, get their own notification channel and
  pop up on screen.

### Changed

- A voice engine your workspace cannot use yet is explained in your language.

## [3.0.3] - 2026-10-22

### Fixed

- Voicemail conversations in the Inbox are labelled Voicemail, and WhatsApp conversations
  WhatsApp, instead of an unknown value.

### Changed

- Call outcomes use the web dashboard's names: Callback requested, Passed to a person and
  Information only.
- Workflow runs say when a team alert went by email or to the app instead of a text.
- The app's components are updated, including the one that delivers notifications.

## [3.0.2] - 2026-10-16

### Fixed

- Meeting rooms offer the minutes only after a meeting ends.
- The billing month reads "Aug 2026" in English.
- An empty inbox offers New message, and an empty call log reads "No calls yet".
- In French, a call's length no longer breaks across lines.

### Changed

- Numbers in use are labelled Active.
- Delete contact and Block caller are shown in red, and Add contact has an icon.
- Workspace settings have a Workspace heading, the Email chip is no longer in capitals, and
  spacing is fixed.

## [3.0.1] - 2026-10-15

### Fixed

- Incoming calls now ring, as your sound settings allow, and respect silent mode and Do Not
  Disturb.
- On a locked phone, an incoming call opens full screen when Android allows it.
- Your devices stop ringing as soon as a call is answered elsewhere or the caller hangs up.
- Support request statuses now appear in your language.

### Security

- Opening the web dashboard from the app is now more secure.

## [3.0.0] - 2026-10-15

District AI is now in Canadian French.
- Live transcript of a call in progress
- Block a caller, and report AI-generated content
- Start a conversation from the Inbox, or send a contact a video call link
- Phone numbers: call routing, release, registrations and carriers
- Booking pages admin, now in the app
- Read a text file into Knowledge

## [2.2] - 2026-10-13

### Changed

- The Phone numbers search opens on your workspace region's country, as on the web.
- The app reads the service's new authenticator step at sign-in. How you sign in does not
  change.

### Fixed

- Fixes the plan name on the Billing page, which showed the plan's internal key (for example
  "VoicePro") instead of its name.
- When your device's notification token changes while you are signed out, the app registers it
  when you sign in instead of reporting an error.

## [2.1] - 2026-10-05

### Added

- District Studio links on distronode.com open the matching screen in the app: Persona, Voice,
  Call handling, Skills, Integrations and Knowledge. Video opens in the browser.

### Changed

- Workspace settings groups the receptionist's settings under District Studio, in the web's
  order and names: Persona, Voice, Call handling, Skills, Knowledge.
- Words from the service follow District Studio, such as the Voice heading, and District Studio
  → Integrations when contact enrichment is off.

## [2.0] - 2026-10-04

### Added

- Voice Studio, in workspace settings: pick a starting point, see the signal chain from Ear to
  Voice with where each part runs and how fast the agent replies, and fine-tune any part of the
  call. Its words follow your portal language.

### Changed

- The agent persona screen keeps the name, greeting, character, language and answer length. The
  voice and engine are set in Voice Studio.

### Removed

- A call no longer offers to play a recording. Calls are not recorded; the transcript is the
  record of what was said.

## [1.2] - 2026-10-02

### Fixed

- After you miss or decline a call, the next calls still ring. Before, they could stop arriving
  until you opened the app.
- If you hang up just after answering, the call no longer connects anyway.
- Tapping a message notification opens that message, not the newest one.
- A draft's pictures are kept when you reopen the conversation.
- A credit under $1 shows its minus sign.
- After a change to the device's security settings, signing in keeps you signed in again.

## [1.1] - 2026-09-28

### Fixed

- You are no longer signed out when a request arrives while your sign-in is being refreshed.
- Hanging up while a call is still connecting now ends it for good, with the microphone off.
- Closing a support request shows "Closing…" while it closes, instead of an error.
- A call, filter or device removal started while a list loads is no longer undone when the
  list arrives.
- Workflow run history from before a reload is no longer shown.

## [1.0] - 2026-09-26

The first release on Google Play.

It covers sign-in through the service's own login page (PKCE), calls and transcripts, the
shared inbox, contacts and their intelligence dossiers, multi-party rooms, the self-managed
softphone for outbound and inbound calls, push notifications, and workspace settings.

[Unreleased]: https://github.com/distronode-corporation/district-android/compare/v3.5.1...HEAD
[3.5.1]: https://github.com/distronode-corporation/district-android/compare/v3.5.0...v3.5.1
[3.5.0]: https://github.com/distronode-corporation/district-android/compare/v3.4.0...v3.5.0
[3.4.0]: https://github.com/distronode-corporation/district-android/compare/v3.3.1...v3.4.0
[3.3.1]: https://github.com/distronode-corporation/district-android/compare/v3.3.0...v3.3.1
[3.3.0]: https://github.com/distronode-corporation/district-android/compare/v3.1.0...v3.3.0
[3.1.0]: https://github.com/distronode-corporation/district-android/compare/v3.0.3...v3.1.0
[3.0.3]: https://github.com/distronode-corporation/district-android/compare/v3.0.2...v3.0.3
[3.0.2]: https://github.com/distronode-corporation/district-android/compare/v3.0.1...v3.0.2
[3.0.1]: https://github.com/distronode-corporation/district-android/compare/v3.0.0...v3.0.1
[3.0.0]: https://github.com/distronode-corporation/district-android/compare/v2.2...v3.0.0
[2.2]: https://github.com/distronode-corporation/district-android/compare/v2.1...v2.2
[2.1]: https://github.com/distronode-corporation/district-android/compare/v2.0...v2.1
[2.0]: https://github.com/distronode-corporation/district-android/compare/v1.2...v2.0
[1.2]: https://github.com/distronode-corporation/district-android/compare/v1.1...v1.2
[1.1]: https://github.com/distronode-corporation/district-android/compare/v1.0...v1.1
[1.0]: https://github.com/distronode-corporation/district-android/releases/tag/v1.0
