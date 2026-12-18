# Changelog

## v1.5.2

### Fixed
- Preserve cryptographic identities and sessions when importing Silence backups across SIM subscription changes.
- Prevent unsafe restoration of pending jobs from Silence backups.
- Reject truncated multipart SMS headers.
- Recover from version tracking preference write failures.

### Changed
- Require explicit consent before collecting diagnostic reports.
- Improve SIM diagnostics and encrypted backup validation.
- Clarify SIM association confirmation during Silence backup import.
- Update dependencies and localization tooling.

### Known limitations

This release addresses new Silence backup imports.
Recovery of identities in previously affected installations
is not included.

Back up your current data before importing a backup. Do not overwrite
your current message history with an older backup.

## v1.5.0

### Added
- Send an optional message after uploading a diagnostic log.
- Show a divider between pinned and regular conversations.

### Changed
- Use SHA-256 for conversation list stable IDs.
- Improve localization tooling and diagnostic deployment.
- Update dependencies, Gradle, AGP, and release tooling.

### Fixed
- Refresh contact avatars when contact photos change.
- Preserve SMS service center data in plaintext XML backups.
- Reduce repeated mark-as-read notification logging.

## v1.4.1

### Changed

- Improved privacy-safe SMS diagnostics, including SIM routing and send-failure details.
- Improved dual-SIM recovery and service-state monitoring.
- Reorganized Settings with separate diagnostics, About, build information, and license sections.
- Updated translations and dependencies.

### Fixed

- Retried transient modem send failures once.
- Recovered stale SIM bindings safely.

## v1.4.0

### Added

- Search across chats and messages.

### Changed

- Added APK signing fingerprints and source commit information to privacy-safe diagnostics.
- Report the default SMS role correctly in diagnostic logs.

### Fixed

- Prevented the master key from being overwritten during repeated initialization.
- Prevented a crash when restoring search after activity recreation.

## v1.3.1

### Fixed

- SMS delivery reports: distinguish network errors from successful delivery and wait for all message parts.
- Crashes when opening details for unsupported message types.
- Clean up completed delivery tracking records.

### Changed

- Improved privacy-safe diagnostics for SMS sending failures.

## v1.3.0

### Added

- Import encrypted backups from a SilenceExport folder.
- Option to hide phone numbers in conversation headers for saved contacts.

### Changed

- Improved privacy-safe diagnostics for SMS sending failures.
- Updated translations and dependencies.

### Fixed

- Persistent job queue compatibility across app updates; preserve unreadable legacy jobs for recovery.
- Notification failures caused by interrupted icon rendering.
- Permissions when sharing diagnostic logs.
- Navigation to web pages from settings.

## v1.2.0

### Added

- Select and copy message text fragments.
- Delete messages from notifications.

### Changed

- Clearer log upload status and save/share actions; no automatic clipboard copy.
- Updated translations.
- Updated AGP to 9.4.0, Gradle to 9.7.1, compile SDK to 37 and core libraries; enabled resource shrinking.

### Fixed

- Clipped message input hint.
- Repeated log uploads on screen recreation.
- Crashes when selecting or previewing notification sounds.
- Invalid conversation message limits.

## v1.1.0

### Added

- Added support for pinning conversations at the top of the chat list.

### Changed

- Improved Simplified Chinese translations.
- Clarified that SMSecure supports text messages only and now reports unsupported incoming MMS messages.

### Fixed

- Fixed failures when Android restricts background starts of the key-caching service.
- Fixed unsafe bitmap cleanup that could prevent images from being processed.
- Centered the SMS character counter.
- Improved identity database compatibility when downgrading the app.

## v1.0.3

### Changed

- Automated Play Store changelog generation and GitHub release notes from `CHANGELOG.md`.
- Derived Android version codes from the version name.

### Fixed

- Restored the invisible 13-space auto-initiate tag instead of showing the `{13}` suffix.
- Avoided contact lookups when Contacts permission is unavailable.
- Used the Android default SMS SIM for recipients without a saved SIM selection on dual-SIM devices.

## v1.0.2

### Changed

- Updated project dependencies and release infrastructure.
- Updated the README with F-Droid installation instructions.

### Fixed

- Fixed identity key generation on first run.
- Fixed a multipart SMS retry storm that could send duplicate key-exchange messages after cellular service was restored.

## v1.0.1

### Added

- Added a GitHub Pages site and configured deployment from the repository root.
- Added `featureGraphics.png`.

### Changed

- Updated Fastlane metadata.
- Updated the application icon size.
- Updated `BUILDING.md`, `.gitignore`, and the privacy policy.
- Clarified the privacy policy for diagnostic log uploads.
- Updated `jackson-core`, `jackson-databind`, and `libphonenumber`.
- Removed unused nested Gradle wrappers.
- Removed debug build suffixes after temporarily adding them during development.

### Fixed

- Fixed Android Auto messaging notifications.

## v1.0.0

### Changed

- Updated library versions.
- Updated `README.md`.
- Marked glossary-affected translations as stale during synchronization.

## 🚀 v1.0.0-alpha — Initial Release (Refactor & Modernization)

This release focuses on a major cleanup and modernization of the codebase, improving stability, security, and maintainability.

### ✨ Highlights

- **Modernized project stack**  
  Updated the entire codebase to align with modern Java, Android SDK, and Gradle standards

- **Removed legacy dependencies**  
  Eliminated outdated and unmaintained libraries:
  `com.amulyakhare.textdrawable`, `org.greenrobot.eventbus`, `org.whispersystems.libpastelog`, `gradle-witness`

- **MMS support removed**  
  Dropped MMS due to low relevance and lack of carrier support

- **Global message search**  
  Search across all conversations

- **Identity verification (MITM protection)**  
  Added secure identity checks via:
  - QR codes  
  - Hex fingerprints  
  - Base64 fingerprints  

- **Localization tooling (DeepL)**  
  Introduced automated translation pipeline for multi-language support

- **Modern notifications**  
  Implemented Android Notification Channels

- **Log collection & sharing**  
  Built-in log capture with upload to paste services (with fallback chain)

### 🧹 Internal improvements

- Removed deprecated APIs and legacy code paths  
- Improved overall app stability and consistency  
- Prepared codebase for future features (e.g., P2P messaging)

## v0.2.0

### Added

- Added a share-message action to the conversation contextual action bar.
- Added a deployment workflow for the Cloudflare log-upload service.
- Added synchronization of the Cloudflare Worker secret during deployment.

### Changed

- Replaced paste-service log uploads with a Cloudflare R2 backend.
- Updated the log-upload backend to v0.2.0.
- Updated `README.md`.

## v0.1.1

### Added

- Added Android Developer Verification support.
- Included the Android Developer Verification registration file in builds.

### Changed

- Updated `/adi-registration.properties`.
- Updated library versions.
- Aligned AndroidX Core with AGP 8.13.
- Updated `README.md`, including Android Developer Verification documentation.

### Fixed

- Fixed the Android Developer Verification registration file path.
