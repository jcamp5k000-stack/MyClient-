# v67 - not compiled or tested on a device

## Old keys in the new app
- **Old keys already work.** The key check uses the same signing keys as every earlier version (v47, v57, v64 and this one match), so a key made by an older
  version is still accepted by the new app as long as it has not expired, is not locked to another phone's id, and was not revoked.
  (A key locked to a device id can stop matching if the app was installed with a different signing key: Android derives the id from that, see CHANGES_v66.)
- **Active keys list (owner).** The list of keys you made lives in the app's private storage, so it is empty on a fresh install. New in Make keys (owner) > Old keys:
  - *Add old keys*: paste your old keys (one per line, extra text around them is ignored). Each is checked against the app's signing key; genuine ones that have not
    expired and are not in the list yet are added, and the app says how many were added, already there, expired or not valid. Free keys are not owner keys and are skipped.
  - *Copy all active*: copies every active key in the list, one per line, so you can keep a copy or move them to another phone.
- The list is also written to a private backup file, so losing the app's preferences no longer empties it.
- If you install the new APK over the old one (no uninstall), the list is kept and nothing needs importing.
