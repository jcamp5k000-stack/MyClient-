# v66 - not compiled or tested on a device

## Remembering your key and your account
- **Key**: saved in three places now: the preferences, a private file, and (when the app has "All files access") a copy in /sdcard/jcamptyz that
  survives uninstall + reinstall. If one is lost the key is brought back from another. The preference is written at once (it used to be written "soon",
  so closing the app right after entering the key could lose it). "Remove" and a revoked key delete all copies.
- **Key screen**: a saved key that is not valid right now (expired, locked to another phone, revoked) is shown again in the box with the reason, instead of an empty box.
- **Account sign-in**: the saved Microsoft session is now written to a temporary file and swapped in (a crash or a closed app can no longer leave half a file),
  with a copy of the previous version as a fallback. It is loaded at start-up by the app itself, not only when the main screen opens, and when the relay starts
  before the screen has loaded it, it reads the file on the spot ("Sign in first" no longer appears with a saved login). If the file cannot be read, the log says why.
- Not changed: the Microsoft login is NOT copied to /sdcard (it holds your account's tokens, which other apps could read). After a full uninstall you sign in once again.

## Why it can still forget (Android, not the app)
Android deletes an app's saved data when it is uninstalled. If a new build is signed with a different key than the installed one, Android refuses to update it and you have to
uninstall first, which wipes the key and the login. Always install the new APK over the old one, and build every version from this project (it ships a fixed app/debug.keystore).
