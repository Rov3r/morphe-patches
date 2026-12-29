# AGENTS.md

## Scope and project

These instructions apply to the entire repository unless a more specific
`AGENTS.md` exists in a subdirectory.

Rov3r Patches is a collection of Android app patches distributed as one
Morphe-compatible `.mpp` bundle. The current VSCO patch ("Download posts")
combines media downloads, profile tools, UI preferences and privacy controls.
It is not a standalone Android application.

## Repository map

- `patches/src/main/kotlin/com/rov3r/patches/vsco/` — Kotlin patch definitions.
  - `Constants.kt`: package and verified app-version compatibility.
  - `Fingerprints.kt`: target bytecode method fingerprints.
  - `DownloadPostsPatch.kt`: resource transformations, patch metadata and
    bytecode hooks; includes the VSCO runtime extension.
- `extensions/vsco/src/main/java/com/rov3r/extension/vsco/` — Java code injected
  into VSCO at patch time.
  - `DownloadPostsPatch.java`: media actions, download destinations, filenames,
    copy and share behavior.
  - `PatchSettings.java`: persisted preferences, settings UI and runtime
    application of UI, media and privacy preferences.
  - `ProfilePhotoPatch.java`: profile-photo viewer and saving.
  - `MorpheDownloadButton.java`, `PatchInitializerView.java`: views inflated
    by patched XML to initialize UI behavior before drawing.
- `extensions/vsco/src/stubs/` — minimal declarations of host app classes;
  not production implementations.
- `patches/src/main/kotlin/util/PatchListGenerator.kt` — generates the published
  patch list from the built bundle.
- `settings.gradle.kts`, `gradle/libs.versions.toml`, module
  `build.gradle.kts` files — patcher plugin, dependency and build configuration.
- `.github/workflows/`, `.github/scripts/`, `.releaserc` — CI, generated
  documentation and release automation.

## Setup and commands

Use Java 21, Android SDK Platform 36 and the checked-in Gradle wrapper. The
VSCO extension currently targets a minimum SDK of 23; guard APIs introduced
after that level. Resolve Morphe dependencies through GitHub Packages using
a token with `read:packages` in the user-level Gradle properties
(`~/.gradle/gradle.properties`), not the repository:

```properties
gpr.user=YOUR_GITHUB_USERNAME
gpr.key=YOUR_GITHUB_TOKEN
```

CI uses the `GITHUB_ACTOR` and `GITHUB_TOKEN` environment variables instead.
Configure the local Android SDK if necessary; never commit credentials or
machine-specific paths.

Run these commands from the repository root:

```sh
# Build the Android patch bundle (patches/build/libs/*.mpp).
./gradlew :patches:buildAndroid --no-daemon

# Discover tasks when changing the build configuration.
./gradlew tasks --all

# Reproduce the non-release CI compilation check (cleans build outputs).
./gradlew :patches:buildAndroid clean --no-daemon

# Regenerate patch metadata when explicitly needed; this modifies patches-list.json.
./gradlew generatePatchesList
```

On Windows use `gradlew.bat` in place of `./gradlew`. Node.js and npm are used
for semantic-release, not for editing or normally building patches. Follow
the workflow's setup when changing release tooling.

## Implementation conventions

- Match the repository's existing Kotlin and Java style: four-space indentation,
  descriptive names, explicit visibility where helpful, and Kotlin official
  style with the IntelliJ IDEA ktlint configuration in `.editorconfig`.
  Avoid unrelated reformatting or dependency upgrades.
- Keep patch-time bytecode and resource transformations in the Kotlin patch
  module; keep Android runtime behavior in the Java extension. Follow the
  existing package naming and patch DSL. Avoid adding runtime dependencies
  without a clear need.
- Keep fingerprints narrowly scoped by known class, parameters, return type
  and other stable evidence. Inspect the actual supported host APK before
  changing a fingerprint, resource ID, reflected member or compatibility
  declaration. Do not guess obfuscated types or widen supported versions
  without validation.
- Check both sides of every injected hook: class descriptors, method names,
  static/instance calling convention, argument types, return types and
  registers must agree with extension code. Keep the extension artifact name
  consistent with `extendWith("extensions/vsco.mpe")`.
- Make resource edits safely repeatable and avoid duplicate views/listeners.
  Check expected layout anchors before transforming required resources; keep
  optional features defensive. Preserve pre-draw initialization to avoid UI
  flicker, and use runtime fallback only where necessary.
- Keep stubs minimal and signature-accurate; do not move stub implementations
  into the injected runtime or ship host APKs/decompiled source.
- Runtime code must tolerate missing resources, null models, reflection
  failures, recycled views and activity lifecycle changes without crashing
  the host. Keep disk/network work off the main thread and UI changes on it.
- Preserve existing settings keys, defaults and user-selected download
  destinations unless a migration or behavior change is explicitly needed.
  Keep toggles reversible and avoid duplicate work on repeated callbacks.
- Respect the existing privacy behavior: never use location in filenames or
  folder organization, avoid logging personal data, and keep downloads and
  sharing within the user's authorized access and chosen destination.
  Preserve filename placeholders `{id}`, `{username}`, `{type}` and
  `{timestamp}` unless intentionally changing the documented contract.

## Verification

There is currently no dedicated checked-in unit/instrumentation test suite.
A successful build is necessary for code changes, but does not prove that
bytecode, resources or extension behavior work on the target app.

- Run the build for changes to Kotlin/Java, resources, dependencies or Gradle.
  For docs-only changes, review Markdown and check the commands/paths against
  source and CI; a full build is optional.
- For runtime or patch changes, use Morphe to apply the built bundle to a
  legally obtained APK for the exact version in `Constants.kt`, then install
  and test on an emulator or device. The currently declared VSCO target is
  489.1 (`com.vsco.cam`); consult the source for future changes.
- Test affected paths and their disabled/default states. As relevant, check
  initial launch, feed/detail views, image and DSCO downloads, folder picker
  cancellation and persistence, filename templates, copy/share, profile
  viewer, settings toggles across navigation/restart, and privacy/media
  controls. Watch logcat for crashes and verify no duplicate buttons or
  layout regressions.
- When APK/device access or build credentials are unavailable, report exactly
  what was and was not verified. Never claim a runtime test passed based on
  compilation alone.

## Git and release workflow

- Use a feature branch and a pull request targeting `dev`; do not push directly
  to `main` or `dev`. Promote reviewed changes by manually opening a PR from
  `dev` to `main`.
  Never bypass branch rules, self-approve, merge, tag or publish a release
  unless explicitly authorized by the repository owner.
- Keep pull request CI read-only. Do not expose credentials, use privileged
  pull_request_target builds, change code owners, or weaken protection rules.
  See `CONTRIBUTING.md` for the maintainer's security and release migration guide.
- Use Conventional Commits, e.g. `fix(vsco): ...`, `feat(vsco): ...`,
  `bump(vsco): ...` for verified app-version support, or `docs: ...` /
  `chore: ...` for non-release maintenance. Commit types influence
  semantic-release; use the actual change type, not `fix` for everything.
- `.releaserc` defines release branches and rules: `dev` is the prerelease
  branch and `main` the stable-channel branch. Note that the current release
  workflow explicitly marks newly published builds as prereleases even on
  `main`. Do not change that policy without an explicit request.
- Do not hand-edit release-generated `patches-list.json`,
  `patches-bundle.json`, `CHANGELOG.md`, the release version in
  `gradle.properties`, or the generated README block between
  `<!-- PATCHES_START ... -->` and `<!-- PATCHES_END -->`.
  Change patch source/metadata or generator logic instead; update the
  hand-written README sections when user-facing behavior changes.
- Do not commit build output, APKs, Gradle/Android caches, local IDE settings,
  tokens, logs or other ignored artifacts.
- Retain GPLv3 licensing, existing notices and attribution. The project's
  name is **Rov3r Patches**; use Morphe only as a descriptive compatibility
  reference in accordance with `NOTICE`.

## Before handing off

Review the diff for scope, unexpected generated changes and sensitive data.
Summarize changes, validation commands and results, the verified target app
version (if applicable), and any remaining manual checks or limitations.
