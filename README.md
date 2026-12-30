# Rov3r Patches

Android app patches maintained by Rov3r and distributed as a single Morphe patch
bundle.

## Add this source

[Add Rov3r Patches to Morphe](https://morphe.software/add-source?github=Rov3r/morphe-patches)

## Patches

<!-- PATCHES_START EXPANDED -->
> **[v0.0.12](https://github.com/Rov3r/morphe-patches/releases/tag/v0.0.12)**&nbsp;&nbsp;•&nbsp;&nbsp;`main`&nbsp;&nbsp;•&nbsp;&nbsp;1 patches total
<details open>
<summary>📦 VSCO&nbsp;&nbsp;•&nbsp;&nbsp;1 patch</summary>
<br>

**🎯 Supported versions:**

| 508 |
| :---: |

| 💊&nbsp;Patch | 📜&nbsp;Description | ⚙️&nbsp;Options |
|----------|----------------|-----------|
| [Download posts](#download-posts) | Adds configurable original-quality downloads, profile tools, feed cleanup, media controls, and privacy options. |  |

</details>

<!-- PATCHES_END -->

## VSCO feature controls

Select the VSCO features independently in Morphe when applying the bundle:

| Patch | Default selection |
| --- | --- |
| Download posts | On |
| Copy media link | On |
| Share media link | On |
| Profile photo viewer (with save action) | On |
| Hide Favorite action | Off |
| Hide Repost action | Off |
| Hide Message action | Off |
| Hide profile Follow button | Off |
| Hide profile Message button | Off |
| Hide membership badge | Off |
| Hide suggested users | Off |
| Hide membership promotions | Off |
| Hide promotional cards | Off |
| Disable video autoplay | Off |
| Always unmute videos | Off |
| Block usage analytics | Off |
| Block marketing attribution | Off |

Selecting any feature adds a shared **Patch Settings** entry above VSCO's Settings
menu. Only installed features appear there. Selected optional UI, media and
privacy features start enabled unless an existing saved preference disables them.
Deselecting a feature at patch time prevents it from taking effect, even if its
old preference is still saved. Select it again to reuse that preference.

Copy and Share are available independently of post downloads in the image post's
three-dot menu; their optional row shortcuts use slots freed by hidden native
actions. Download organization (remembered folder, optional username subfolders,
filename template and timestamp) is shared by post downloads and profile photo
saving, rather than listed as standalone patches. Filename templates support
`{id}`, `{username}`, `{type}`, and `{timestamp}`. Location is never used in
filenames or folder organization.

When upgrading from the old combined patch, explicitly select any previously
used optional UI, media or privacy feature to retain it. If removing all patches,
turn off "Disable video autoplay" first if previously enabled, so that its saved
native autoplay setting can be restored before the extension is removed.

## Build

1. Install Java 21 and Android SDK Platform 36.
2. Add a GitHub token with `read:packages` to your user-level Gradle properties:

   ```properties
   gpr.user=YOUR_GITHUB_USERNAME
   gpr.key=YOUR_GITHUB_TOKEN
   ```

3. Run:

   ```powershell
   .\gradlew.bat buildAndroid
   ```

The patch bundle is written to `patches/build/libs/`.

## Releases

The included workflows publish prereleases from `dev` and stable releases from
`main`. Use semantic `feat:` and `fix:` commits so the release workflow updates
the bundle metadata, changelog, and patch list automatically.

## License

GPLv3. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
