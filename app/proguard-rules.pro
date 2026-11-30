# Names are kept: the point of shrinking is the download size, and crash traces stay readable.
-dontobfuscate

# Called from pocketbolt.c / by name only.
-keep class app.pocketbolt.guest.Native { *; }

# Started by name, over adb.
-keep class app.pocketbolt.control.Main { public static void main(java.lang.String[]); }
