# Third-party software

Pocketbolt's own code is under the [MIT licence](LICENSE). A built APK also contains:

| What | Licence | Where it is | Source |
| --- | --- | --- | --- |
| [PRoot](https://github.com/termux/proot), Termux's version, v5.1.107.102 | [GPL-2.0-or-later](LICENSES/GPL-2.0.txt) | `libproot.so`, `libproot_loader.so`, separate programs the app starts | `proot-5.1.107.102.zip` |
| [talloc](https://talloc.samba.org/) 2.4.3 | [LGPL-3.0-or-later](LICENSES/LGPL-3.0.txt) (which adds to the [GPL-3.0](LICENSES/GPL-3.0.txt)) | linked into `libproot.so` | `talloc-2.4.3.tar.gz` |
| AndroidX and Jetpack Compose | [Apache-2.0](LICENSES/Apache-2.0.txt) | app code | [android.googlesource.com](https://android.googlesource.com/platform/frameworks/support/) |
| Kotlin, kotlinx.coroutines, kotlinx.serialization | [Apache-2.0](LICENSES/Apache-2.0.txt) | app code | [github.com/JetBrains/kotlin](https://github.com/JetBrains/kotlin), [github.com/Kotlin](https://github.com/Kotlin) |
| JSpecify annotations, Guava ListenableFuture | [Apache-2.0](LICENSES/Apache-2.0.txt) | app code | [jspecify](https://github.com/jspecify/jspecify), [guava](https://github.com/google/guava) |
| Bionic libc (Android NDK) | [BSD](https://android.googlesource.com/platform/bionic/+/refs/heads/main/libc/NOTICE) | linked into `libpocketbolt_bridge.so` | [bionic](https://android.googlesource.com/platform/bionic/) |

Because PRoot links talloc, the PRoot binary as a whole is under the GPL, version 3 or later.

## Corresponding source

Every release has a file `third-party-sources-<version>.zip` with the exact PRoot and talloc
archives that release was built from, the build script ([native/build.sh](native/build.sh),
which also holds the few lines of configuration they are built with) and the licence texts.

## Not included

Ubuntu and the agent command line tools (Claude Code, Codex, Antigravity) are not part of
Pocketbolt. The app downloads them from their publishers when you press the buttons, and
they are under their publishers' own terms.
