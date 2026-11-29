#!/usr/bin/env bash
# Builds the native pieces Pocketbolt ships in jniLibs/<abi>:
#
#   libproot.so          PRoot (termux fork), an executable despite its name
#   libproot_loader.so   PRoot's ELF loader, also an executable
#   libpocketbolt.so        JNI: pty + process-group helpers          (native/src)
#   libpocketbolt_bridge.so stdio <-> app unix socket, static binary  (native/src)
#
# They are named lib*.so because the only directory an app may execve() from on
# Android 10+ is its nativeLibraryDir, and the installer only unpacks lib*.so.
#
# Sources are pinned by SHA-256. Runs under Git Bash, Linux or macOS.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
cache="$here/.cache"
jni="$here/../app/src/main/jniLibs"
API=30

PROOT_VERSION=5.1.107.102
PROOT_SHA256=30d12a6e2cc4147123756ff58edea262d3083bbc238c12d0ab9b39e3d1c40852
TALLOC_VERSION=2.4.3
TALLOC_SHA256=dc46c40b9f46bb34dd97fe41f548b0e8b247b77a918576733c528e83abd854dd

case "$(uname -s)" in
  MINGW*|MSYS*) host=windows-x86_64; sdk="${ANDROID_HOME:-$(cygpath -u "$LOCALAPPDATA")/Android/Sdk}" ;;
  Darwin)       host=darwin-x86_64;  sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}" ;;
  *)            host=linux-x86_64;   sdk="${ANDROID_HOME:-$HOME/Android/Sdk}" ;;
esac
ndk="${ANDROID_NDK_HOME:-$(ls -d "$sdk"/ndk/* | sort -V | tail -1)}"
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"
STRIP="$bin/llvm-strip"
READELF="$bin/llvm-readelf"

fetch() { # url sha256 file
  mkdir -p "$cache"
  if [ ! -f "$cache/$3" ]; then
    echo "fetch $1"
    curl -fsSL -o "$cache/$3.part" "$1"
    mv "$cache/$3.part" "$cache/$3"
  fi
  echo "$2  $cache/$3" | sha256sum -c --quiet - || { rm -f "$cache/$3"; echo "checksum mismatch: $3"; exit 1; }
}

fetch "https://github.com/termux/proot/archive/v$PROOT_VERSION.zip" "$PROOT_SHA256" "proot-$PROOT_VERSION.zip"
fetch "https://www.samba.org/ftp/talloc/talloc-$TALLOC_VERSION.tar.gz" "$TALLOC_SHA256" "talloc-$TALLOC_VERSION.tar.gz"

[ -d "$cache/proot-$PROOT_VERSION" ]   || (cd "$cache" && unzip -q "proot-$PROOT_VERSION.zip")
[ -d "$cache/talloc-$TALLOC_VERSION" ] || (cd "$cache" && tar xzf "talloc-$TALLOC_VERSION.tar.gz")
P="$cache/proot-$PROOT_VERSION/src"
T="$cache/talloc-$TALLOC_VERSION"

build() { # abi triple
out="$jni/$1"
obj="$here/.build/$1"
# Call clang directly: the per-target wrappers are .cmd files on Windows and
# mangle quoted -D arguments.
CC=("$bin/clang" "--target=$2$API")
echo "== $1"
rm -rf "$obj"; mkdir -p "$obj/proot" "$out"

# ---- talloc: one file, with the tiny slice of libreplace it needs ----------
mkdir -p "$obj/talloc"
cat > "$obj/talloc/replace.h" <<'H'
#pragma once
#include <errno.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/param.h>
#include <sys/types.h>
#include <unistd.h>
#define _PUBLIC_
#define HAVE_VA_COPY 1
#define HAVE_CONSTRUCTOR_ATTRIBUTE 1
#define TALLOC_BUILD_VERSION_MAJOR 2
#define TALLOC_BUILD_VERSION_MINOR 4
#define TALLOC_BUILD_VERSION_RELEASE 3
#ifndef MIN
#define MIN(a,b) ((a)<(b)?(a):(b))
#endif
#ifndef MAX
#define MAX(a,b) ((a)>(b)?(a):(b))
#endif
#define discard_const(ptr) ((void *)((uintptr_t)(ptr)))
#define discard_const_p(type, ptr) ((type *)discard_const(ptr))
#define HAVE_INTPTR_T 1
H
"${CC[@]}" -O2 -w -D__STDC_WANT_LIB_EXT1__=1 -I"$obj/talloc" -I"$T" -c "$T/talloc.c" -o "$obj/talloc/talloc.o"
echo "talloc ok"

# ---- proot -----------------------------------------------------------------
cat > "$obj/proot/build.h" <<H
#ifndef BUILD_H
#define BUILD_H
#undef VERSION
#define VERSION "v$PROOT_VERSION"
#define HAVE_PROCESS_VM
#define HAVE_SECCOMP_FILTER
#endif
H
CPP=(-D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -DARG_MAX=131072 "-DPROOT_UNBUNDLE_LOADER=\"/nonexistent\""
     -I"$obj/proot" -I"$P" -I"$T")

arch() { # constant from arch.h
  "${CC[@]}" -E -dM -DNO_LIBC_HEADER "$P/arch.h" | awk -v k="$1" '$2==k{ $1="";$2=""; sub(/^ +/,""); print }'
}
LOADER_ADDRESS="$(arch LOADER_ADDRESS)"
LOADER_ARCH_CFLAGS="$(arch LOADER_ARCH_CFLAGS)"

# loader first: proot needs to know an offset inside it
L=(-fPIC -ffreestanding $LOADER_ARCH_CFLAGS -O2 -w -fno-stack-protector)
"${CC[@]}" "${CPP[@]}" "${L[@]}" -c "$P/loader/loader.c"   -o "$obj/proot/loader.o"
"${CC[@]}" "${CPP[@]}" "${L[@]}" -c "$P/loader/assembly.S" -o "$obj/proot/assembly.o"
"${CC[@]}" -static -nostdlib "-Wl,--build-id=none,-Ttext=$LOADER_ADDRESS,--rosegment,-z,noexecstack" \
  -o "$obj/proot/loader" "$obj/proot/loader.o" "$obj/proot/assembly.o"
if [ -n "$(arch HAS_POKEDATA_WORKAROUND)" ]; then
"$READELF" -s "$obj/proot/loader" | awk '
  $NF=="pokedata_workaround"{p=$2} $NF=="_start"{s=$2}
  END{ print "#include <unistd.h>"; printf "const ssize_t offset_to_pokedata_workaround=(0x%sL-0x%sL);\n", p, s }' \
  > "$obj/proot/loader-info.c"
else
  : > "$obj/proot/loader-info.c"
fi

srcs=$(awk '/^OBJECTS/{on=1} on&&NF==0{exit} on' "$P/GNUmakefile" | grep -oE '[a-z0-9_/-]+\.o' | sed 's/\.o$//')
objs=()
for s in $srcs; do
  o="$obj/proot/$(echo "$s" | tr / _).o"
  "${CC[@]}" "${CPP[@]}" -O2 -w -include string.h -c "$P/$s.c" -o "$o"
  objs+=("$o")
done
"${CC[@]}" -O2 -w -c "$obj/proot/loader-info.c" -o "$obj/proot/loader-info.o"
"${CC[@]}" -o "$obj/proot/proot" "${objs[@]}" "$obj/proot/loader-info.o" "$obj/talloc/talloc.o" \
  -Wl,-z,noexecstack -Wl,-z,max-page-size=16384
"$STRIP" -o "$out/libproot.so" "$obj/proot/proot"
"$STRIP" -o "$out/libproot_loader.so" "$obj/proot/loader"
echo "proot ok ($(echo "$srcs" | wc -w) sources)"

# ---- ours ------------------------------------------------------------------
if [ -f "$here/src/pocketbolt.c" ]; then
  "${CC[@]}" -D_GNU_SOURCE -O2 -Wall -Wextra -fPIC -shared -Wl,-z,max-page-size=16384 -o "$obj/libpocketbolt.so" "$here/src/pocketbolt.c"
  "$STRIP" -o "$out/libpocketbolt.so" "$obj/libpocketbolt.so"
fi
if [ -f "$here/src/bridge.c" ]; then
  "${CC[@]}" -D_GNU_SOURCE -O2 -Wall -Wextra -static -o "$obj/bridge" "$here/src/bridge.c"
  "$STRIP" -o "$out/libpocketbolt_bridge.so" "$obj/bridge"
fi
ls -l "$out"
}

build arm64-v8a aarch64-linux-android
# For the emulator only: debug builds include it, release builds do not.
build x86_64 x86_64-linux-android
