# File gần đây

A tiny Android app (≈40 KB) that lists every document on the phone **newest first**, with
one-tap filters by type — MD · PDF · HTML · DOCX · XLSX · PPTX · TXT · EPUB · ZIP · APK — and a
search box over file names.

- **Tap** a file to open it in its default app; **long-press** for *Open with…*, *Share…*,
  *Copy path*.
- Also works as a **file picker** for other apps (`ACTION_GET_CONTENT`): it shows up in the
  system picker's "Browse files in other apps" row, and [MD Reader](https://github.com/binhphuong-ab/md-reader)
  calls it directly from its folder button.

## How it works

- One `MediaStore.Files` query for all supported extensions, sorted by `date_modified`;
  chips and search filter that list in memory.
- `FilesProvider` — a minimal read-only stand-in for AndroidX `FileProvider` — lends other
  apps read access to one file at a time (`content://com.binhphuongab.recentfiles.files/f/…`).
  Picker results carry a persistable grant.
- Needs Android 11+ and the **All files access** permission to see documents other apps saved.

## Build

No Gradle, no AndroidX — plain Java compiled straight with the SDK tools:

```bash
./build.sh              # build, install on the connected phone, grant All files access
./build.sh --no-install
```

Needs the Android SDK (build-tools 35, platform android-35), JDK 17 and `adb`.
