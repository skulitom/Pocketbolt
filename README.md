# Pocketbolt

![A little lightning bolt in a pocket watches a command appear on a card, a finger taps Run, and the bolt hops while the output fills in](docs/media/banner.gif)

**AI coding agents on your Android phone, working on the phone itself.** Pocketbolt runs
Claude Code, Codex and Antigravity's own command line tools on the device, next to your
photos, downloads and documents. No PC, no server, no root, no terminal.

[Download the latest release](https://github.com/skulitom/Pocketbolt/releases/latest) ·
[How it works](docs/ARCHITECTURE.md) · [Add another agent](docs/ADDING-AN-AGENT.md)

- **A Run button on every command the agent suggests.** Tap it, and you and the agent both
  see the live output, the exit code and the log. You can edit the command first, type into
  it while it runs, or stop it.
- **Phone control.** Agents change Android's settings, manage apps, read the screen and use
  other apps for you, all on the phone: no computer, no root. See [below](#phone-control).
- **Agents also work on their own.** In Auto mode they run commands themselves and hand you
  one only when it needs you. "Ask first" asks before each step; "Full access" never asks.
- **In the background.** They keep going while you use other apps, and tell you when they are
  done or need you.
- **Share into it.** Send photos, files or text from any app to an agent, or attach them with +.
- **A real Linux.** Ubuntu 24.04 with `apt`, Python, Node, ffmpeg and whatever else you
  install, plus Android's own shell.
- **Your subscription.** Sign in to each agent with its maker's own sign-in. Pick the agent,
  model and effort per chat.
- **What is left of your plans**, as each agent's own CLI reports it: the 5-hour and weekly
  limits, and those of single models. Over the chat, in the list of chats, in a home screen
  widget and in notifications.
- **Slash commands and `@file`**, with suggestions as you type.
- **Updates itself** from this repository's releases.

![Three screens: the start of a chat with ideas to tap, a chat where an agent offers a command with Run, Edit and Skip, and the list of chats](docs/media/screens.png)

## Before you install

Read this part.

- **Agents act on your real files.** With "All files access" on, an agent can change, move or
  delete anything in shared storage, and Android has no undo. Agents start in Auto, where the
  maker's own reviewer is the only thing between them and your files. Switch an agent to "Ask
  first" in the chat if you would rather approve each step. "Full access" removes the reviewer
  too: only give it for work you could redo. Leave file access off and it sees
  only its own folder.
- **Phone control is powerful.** Read [its section](#phone-control) before you turn it on.
- **proot is not a sandbox.** What runs inside can reach everything the app can, including
  the agents' sign-ins.
- **It is young.** It has been tested on one phone (Xiaomi POCO C65, Android 15). It needs a
  64-bit ARM phone with Android 11 or later, about 2 GB of free space and some patience.
- Not from a store: you install an APK, and Android will warn you about that.

## Install

1. Download `pocketbolt-<version>.apk` from the
   [latest release](https://github.com/skulitom/Pocketbolt/releases/latest) and open it.
   Every release is signed with the same key; its certificate's SHA-256 is
   `7d1ba6c005193ccd79846ec70b2ff7aaac9de5ccacb1da1f9a02897fea542f07`.
2. Press **Install Linux** (28 MB).
3. Install the agents you have a subscription for, and sign in to each.
4. Turn on file access if you want agents to see your files, and allow updates if you want them.

## Phone control

Turn it on once, on the phone: **Settings, Phone control, Turn on** shows you where in Android's
accessibility settings. It stays on when the phone restarts. If Android calls the setting
restricted, as it does for some apps that are not from a store, App info has *Allow restricted
settings* in its menu.

Updates leave it on. Should the phone turn it off all the same, as the cleaners of some makers do,
Pocketbolt tells you, with what did it and a button to turn it on again. On Xiaomi, Redmi and POCO
phones, allow **Autostart** (Settings, This phone) and lock Pocketbolt in the list of recent apps.

From then on an agent can open apps and pages of the settings, read what is on the screen, tap,
swipe and type. It asks first: allow one step, or let it go ahead for 30 minutes. In a chat with
full access there is **Stop asking** instead, which you can keep over updates with your
fingerprint or PIN. A strip at the top of the screen shows when one is at work, with **Stop**.
Deleting, sending, paying, installing and granting rights are asked about every time, over the app
they are about, as far as they can be told from what is written on the button (in English). Agents
cannot type into password fields or work Pocketbolt's own buttons.

Agents name things by their words, so it does not matter where they sit, and can send a whole job
as a list of steps: you see the list and allow it, and it runs by itself, with nothing in between.

What Android closes to everybody without root stays closed, such as other apps' databases and the
layout of the home screen app. For Xiaomi phones there is `phone miui-backup`: if a local backup
you made holds what you want changed, an agent can edit a copy of it, and you restore that.

**Think about what you allow.** An agent that has been misled by something it read can do with the
phone what somebody holding it unlocked could, and what it sees on the screen goes to its maker.
Some banking apps refuse to run while an app has this kind of access, and Android's Advanced
Protection does not allow it.

**Optional: adb rights.** A few things have no button, such as removing built-in apps. For those,
plug the phone into a computer with USB debugging on, and run (in PowerShell or any Unix shell):

    adb shell 'CLASSPATH=$(pm path app.pocketbolt | cut -d: -f2) app_process / app.pocketbolt.control.Main'

It lasts until the phone restarts, over updates of Pocketbolt too, with no Wi-Fi and no open port.
Turning USB debugging off ends it, and on some phones so does changing the USB mode. Xiaomi, Redmi
and POCO phones want "USB debugging (Security settings)" as well. In Auto, agents look things up
by themselves with it, and ask before they change something.

## Updates

Pocketbolt looks at this repository's latest release a few times a day, downloads it
(about 3 MB, also on mobile data) and installs it when nothing is running and the app is not on
screen. A file is accepted only if its size and SHA-256 match the release and it is signed with
the key the installed copy is signed with. Google Play Protect may ask to scan a version it has
not seen before, and some phones ask for a tap of their own; an update that was not let through
waits in Settings, under "Update now". An agent can look
for one too, with `phone update`. All of it can be turned off in Settings.

## The agents

Pocketbolt contains none of them. Each is downloaded unmodified from its maker by its maker's
installer, uses its maker's sign-in, and is yours to use under that maker's terms:
[Claude Code](https://code.claude.com/docs/en/legal-and-compliance),
[Codex](https://openai.com/policies/terms-of-use/),
[Antigravity](https://antigravity.google/terms). Pocketbolt never sees your password, and the
only servers it talks to itself are Ubuntu's, once, and GitHub's, for updates. It is an independent project, not
affiliated with or endorsed by Anthropic, OpenAI or Google.

## Build

Needs the Android SDK (platform 36), an NDK and JDK 17 or later.

    bash native/build.sh          # proot and helpers, from pinned sources
    ./gradlew :app:assembleDebug
    adb install -r app/build/outputs/apk/debug/app-debug.apk

Tests: `./gradlew :app:testDebugUnitTest`. With `-PubuntuTar=<ubuntu-base tarball>` they also
unpack the real image. A build you sign yourself cannot update from these releases; point
`REPO` in `app/build.gradle.kts` at your own.

The art is drawn with [Pixelbolt](https://github.com/skulitom/Pixelbolt) by
[art/build.py](art/build.py).

## Licence

[MIT](LICENSE). The app also ships proot (GPL-2.0-or-later) and talloc (LGPL-3.0-or-later);
their sources come with every release. See [THIRD-PARTY.md](THIRD-PARTY.md).
