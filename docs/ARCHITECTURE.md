# Architecture

```
 Android app (Kotlin, Compose)                      guest (Ubuntu under proot)
 ─────────────────────────────                      ──────────────────────────
 ui/       chat, run cards, setup, mascot (art/build.py)
 Inbox     files other apps share     Notify   notifications and their buttons
 update/   new versions, from GitHub releases     Usage, UsageWidget   what is left of the plans
 chat/     one Chat per conversation
 engine/   Engine ◀── stream-json / JSON-RPC ─────▶ claude, codex, agy
                          pipes                        │ stdio MCP
 bridge/   unix socket ◀───────────────────────────── pocketbolt-bridge, phone, open-url
 control/  phone_touch, phone_screen ── Hands: the accessibility service, in the app
           phone_shell ── binder ───────────────────▶ Main: a process of adb's user, outside the app
 runs/     every command ── pty ──────────────────▶ bash -c …
              │                        └ or Android's /system/bin/sh, without proot
              └─ /pocketbolt/runs/<id>/run.json, output.log   (readable from the guest)
 guest/    proot command line, Ubuntu image, pty spawn (native/src/pocketbolt.c)
```

## Decisions

**proot, not a patched binary.** Agent CLIs are Linux programs that expect glibc,
`/etc/resolv.conf`, `/tmp`, `/usr/bin/env`, and a package manager for the tools they
call. proot gives them all of that without root. The price is slower system calls.

**Executables live in the APK.** Since Android 10 an app may not `execve` files from
its data directory. proot and its loader ship as `lib*.so` and run from
`nativeLibraryDir`; the loader then maps guest programs, which is allowed. So the app
can target a current SDK instead of staying on 28 as Termux does.

**A unix socket, not a port.** Every app on the phone can connect to 127.0.0.1. The
bridge socket is in app-private storage, and the peer's uid is checked as well.

**A run belongs to the person.** `Runs.start` is only reachable from a tap. An agent
can propose (`suggest_command`, or a code block), wait, and read; it cannot press Run,
and it cannot type into a running command. Its own shell tool is separate, and goes
through its own permission mode: in Auto it runs commands itself, and offers one only
when asked to or when the command needs the person. Both reach Android's own shell, the
card with target `android`, the agent's shell with the `android` command.

**What is approved is what is shown.** Commands on run and permission cards are wrapped,
never cut off; characters that draw nothing or reorder text are spelled out
(`ui/Visible.kt`); a card that has to scroll says so.

**One record, two readers.** The card on screen and what the agent is told come from
the same `Run` and the same log file. Output is cleaned once (`runs/Cleaner.kt`:
escape sequences dropped, carriage returns applied), then shown and logged.

**How the agent hears about a run:**
1. `suggest_command` is waiting for it: the result is the tool result. If the person writes
   something instead of deciding, the call returns so that the agent can answer, and the
   command stays on offer; what becomes of it later arrives as in 2.
2. Otherwise, with "Send results to the agent" on, it arrives as a message when the
   command ends, or when the current turn does.
3. With that off, it is attached to the person's next message.
4. At any time, through `read_run`, `list_runs` or the log file.

Command output reaches the agent inside a tag with a random name, marked as data, so
that text printed by a command cannot close the tag and speak as the person.

**Auto by default, with the maker's own reviewer.** Each agent starts in its "works on
its own" mode: Claude's `auto`, Codex's `auto_review`, Antigravity's `auto`.

**Full access is a choice, and Pocketbolt's own.** So that an agent can work unattended, a
person can give it full access: explained and confirmed once per agent, shown in amber
wherever it applies, never a starting point. It is not a CLI's skip-all-checks flag: the
CLI runs in its asking mode, and `Chat` answers "allow". Questions only a person can answer
(a choice, a go-ahead for a plan) still wait for them.

**Phone control needs no computer.** Android gives an app no way to change settings, see the
screen or touch other apps, except as an accessibility service. `control/Hands.kt` is one: the
person turns it on once, on the phone, and Android binds it again after every restart. It reads
windows as a list of things with places (`Screen.kt`), makes gestures, types, and opens apps and
settings pages. It follows no events, and does nothing unless `PhoneTools` calls it. It is not
declared a tool for people with disabilities, because it is not one, so Android's Advanced
Protection shuts it out. There is nothing in Pocketbolt that turns it on by itself.

**Things by name, and jobs as lists.** A step can say what it is about in words (`ScreenText.find`:
called exactly that, or the only one whose words contain it; two are an error, never a guess), or
by an id, and then works the thing itself where its app allows that, with the actions it offers,
before falling back to a touch. A list of steps is shown and allowed at once, runs in the app
without the model in between, waits for what each step is about, and stops at the first that does
not work. In a list things can only be named: a place says nothing to the person who allows it.
Steps that are asked about every time still are.

**What is closed stays closed.** Launchers guard their layout with a permission for system apps
(checked on Google's, as adb's uid), so there is no way in without root, and none is tried. A
backup that the person made is theirs, though: `bridge/MiuiBackup.kt` lists, reads and replaces one
file in a copy of one of Xiaomi's, byte for byte the same otherwise. The person restores it.

**adb's rights are an extra.** What has no button needs `pm`, `appops` and the like with adb's
uid. `control/Main.kt`, a class in the APK, is started by a person over adb (`app_process`, as
scrcpy and Shizuku do), detaches, and stays until the phone restarts. There is no port to find and
no Wi-Fi involved. It hands a binder to the app's own process through a content provider that
Android resolves, finds the app again when it restarts, and becomes the new version of itself
when the app is updated. The command a person types loads the installed APK and no other file:
a script in storage could have been changed by an agent.

**Who may use either is decided in the app, in one place.** Agents run as the app's uid, but in
other processes: the service and the binder are in none of them. They get there by asking
(`control/PhoneTools.kt`), and the CLIs' own permission modes play no part. It follows the chat's
mode: in Auto an agent asks, and the person can let agents go ahead for half an hour; with adb's
rights it looks things up by itself (`Lookup`: a short list of commands, with no way to chain
another). In full access it asks once. What cannot be undone, speaks to others, costs money or
widens an agent's rights is asked about every time (`Grave` for commands, `GraveTouch` for what
is written on a button and around it): guards against slips, not against somebody trying to get
past them. These answers are kept in memory, never in a file that could be written by an agent.

**What is lost is said.** An update ends the app's process, and Android binds the service again
within seconds (checked on Android 14, also through the app's own updater). Phone makers' cleaners
may take it away for good, and nothing in Pocketbolt can or should turn it on again. So
`control/Watch.kt` notes that it was on, looks whether it still is after each start, waits for a
slow phone, tells "off" from "on in the settings, but never started", asks Android's record of
process ends why, and says it: in a notification, over the chat, in Settings, and to the agent that
tries. Nothing depends on that note.

**"Stop asking" can be kept.** An update or a restart would bring the questions back. Written to a
file it would be worth nothing, because agents can write the app's files. `control/Keep.kt` signs it
with a key that Android's key store made and lets be used once for each fingerprint or PIN. Looked at
again at each start: that the key was made there (not imported by somebody who kept a copy), that it
asks every time, and that the signature is its own. Deleting either only brings the questions back.

**The question is asked where the person is.** Over the app it is about (`Overlay`), in
Pocketbolt's words ("Tap “Clear data” in Settings"), with the agent's own words below them and
marked as such. After a yes, what is at that point of the screen has to be what was asked about,
or nothing happens. Whenever an agent works in another app, a strip says so, with Stop.

**Agents do not work Pocketbolt.** `Hands` refuses points on Pocketbolt's windows and leaves them
out of what it reads, and refuses password fields. Android marks what adb injects with the virtual
keyboard's device id, whatever it claims; the activity and the overlay drop that. Run and Allow in
a notification do nothing within a second of a touch or command of an agent's, and permission for
the phone is never given from a notification at all.

**A command that ends is gone.** `Main` makes itself the reaper of whatever its commands leave
behind, runs one at a time, and kills what is left when it ends, runs out of time, is stopped, or
the app goes away.

**What is left of a plan is what its CLI says.** Pocketbolt never touches a sign-in, so it asks
the CLIs, each in the way it offers (`engine/Limits.kt`): Claude Code's control request `get_usage`,
Codex's `account/rateLimits/read` and its notifications, Antigravity's `agy -p /usage` in JSON. None
of them calls a model. A chat's running process is asked after a turn; otherwise one is started just
for the question, seldom and one at a time (`Usage.kt`). Nothing is assumed about which limits there
are: windows, groups and names come from the answer, and one that a maker stops reporting is gone
from the screen. Where there is room for one number, it is the least that is left of the limits that
count for the model in question. A window whose end has passed is whole again without asking.
Starting the app no longer checks sign-ins by itself, only opening it does, so that the widget's
hourly refresh costs one start of each CLI and not two.

**Connectors are off.** A Claude account's connectors (mail, drive, calendar) would
attach to every chat, at a large cost in context, and would put a mailbox within reach
of an agent that is reading arbitrary files. Settings has a switch.

**Agent processes are disposable.** One per open chat, started on the first message,
closed after four idle minutes to give the memory back, and resumed by the CLI's own
conversation id.

**Updates come from GitHub releases, and the key decides.** `update/Updater.kt` asks for
the latest release a few times a day (a persisted `JobScheduler` job), downloads the APK and
checks its size and SHA-256 against the release, then package, version and signing
certificate against the installed copy, before Android is asked to install it; Android
checks the last three again. Nobody who can push to the repository can publish an update
without the release key, which is on no server. It installs when no command or agent is
running and the app is not on screen. A "no" to Android's question is remembered for that
version.

**Nothing is approved unread, notifications included.** A notification's quick button is
there only when the whole command fits on the one line a folded notification shows, and
only on an unlocked phone; the agent's description of it comes after, never instead.

**Files come in as themselves.** What another app shares, or the person attaches, is passed
to the agent as a path: the original where it is in shared storage, so that work happens on
the real file, otherwise a copy in `/pocketbolt/inbox/<chat>/`, deleted with the chat. Only
`content:` links are taken, and never ones from this app's own provider, so that no other
app can make Pocketbolt hand an agent its private files.

**Working can be looked into.** The row under a running chat opens to show thoughts, the
running command and its output so far, the busiest programs and when the agent was last
heard. Every engine keeps a `Trace` of the last messages in both directions, in memory
only, for the Activity view, next to the agent's own log. An agent that says nothing for a
minute, with no tool running, is pointed out. Stop that gets no reaction ends the process,
and a message that cannot be dealt with is noted and skipped, never the last one read.

**The chat and the agent's conversation are two things.** `chat/Context.kt` keeps them
together. A message counts as received only when the agent does something after it; until
then it is `pending`, is marked as such once nothing runs, and goes along with the next one.
A conversation that had to be started anew is given the chat so far. An agent that does not
open a conversation in 90 seconds is restarted once with the message, then reported.

**A turn that was cut off says so.** If Android kills the app mid-turn, the chat ends with a
note and a Continue button.

**The phone may sleep while a card waits.** A foreground service keeps the process
alive while anything is open, but the CPU wake lock is held only while a command or an
agent is doing something, not while the next move is a tap.

## Limits worth knowing

- Not root. Other apps' private data is out of reach, with phone control too.
- Force-stopping Pocketbolt turns its accessibility service off; Android does that. Makers with
  aggressive task killers may too. Secure windows can be listed, but their pictures are black.
- adb's rights end when the phone restarts, and whenever Android restarts its adb service:
  when USB debugging is turned off, and on some phones when the USB mode is changed. Android
  ends everything that service ever started, and leaves no way out of its control group. Makers keep some
  things from adb as well: Xiaomi wants "USB debugging (Security settings)" for touches and
  permissions, and refuses to remove some of its own apps. Screens that apps mark as secure come
  out black.
- `--kill-on-exit`: when a command's main process ends, whatever it left in the
  background ends too.
- Android 12+ kills child processes beyond 32 across all apps ("phantom processes").
  Developer options has a switch, "Disable child process restrictions". Pocketbolt does
  not change it.
- Command logs are capped at 20 MB each. Chats and logs stay on the phone, and are
  excluded from backups.
- Sign-in output is never written to disk, so one-time codes do not end up in logs
  that an agent can read.

## Security notes

- The agents' credentials sit in app-private storage, readable by whatever runs in
  the guest: the agent itself, and every command that is run there. That is the same
  trust level as a CLI on a laptop.
- proot is not a security boundary, and `android` runs outside it: what an agent runs
  there can also reach Pocketbolt's own private files, such as its settings and chats.
- From an app's uid Android 15 refuses `am start`, `am broadcast`, `settings`, `input`
  and `screencap` (checked on the POCO C65), so the shell cannot be used to get around
  `phone open` and `phone share`, which ask.
- With "All files access", an agent can change the person's real files. In the default
  mode, Auto, it does so without asking; only the maker's reviewer stands in between.
  "Ask first" is one menu away, per agent.
- Within the half hour, or with full access, an agent with phone control can do what anyone
  holding the unlocked phone (and, with adb's rights, an adb cable) could: read messages on the screen, type, send.
  That includes ways around the guards above that take some doing, such as accessibility actions
  from a program of its own. What it reads may try to talk it into something. The answer to that
  is not to give it more than the task needs.
- An agent can change the app's private files (see above), and so a chat's mode. That alone gives
  it no phone control: the person's answer is not in a file it could write. But after "Stop asking",
  a chat that an agent has put into full access counts as one, once the app has restarted. With
  "Keep it" that lasts until "Ask again".
- The debug build has two adb-only receivers: `DebugExec` runs a script inside the
  app, `DebugUi` presses Pocketbolt's own buttons. Both require
  `android.permission.DUMP`, which only adb and the system hold, and both are absent
  from release builds.
