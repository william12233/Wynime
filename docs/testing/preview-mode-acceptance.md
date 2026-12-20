# Android preview mode acceptance

Use the same phone, theme, language, orientation and system font size for both modes. Use an ordinary fixture with sample covers, episode IDs, portrait MP4, extensionless HLS and an invalid stream. Use separate local fixture accounts and storage; production credentials are not required.

- Identity: inspect both APKs with Android Build Tools. The preview is `com.wynime.app.debug2` with the fixed preview certificate and `Wynime 預覽版` in default, Traditional Chinese and Simplified Chinese launcher locales. The production app keeps its own ID and existing labels.
- Navigation: tap the mode row once from Settings. Open Explore, category, search, title details and Downloads; then switch back through the same row. The theme remains consistent; a cold launch returns to General.
- Isolation: seed a favorite, progress entry, cache and source in each mode. Each mode displays only its own entries; switching modes or restarting does not delete them. General-mode mature Bangumi art stays blurred.
- Screens: take same-size screenshots of detail, horizontal episode cards, episode picker and the dedicated download page in each mode. Unsupported or missing metadata is omitted and each remaining field is shown once.
- Playback: open portrait fullscreen and use system Back; playback returns to the correct page and audio stops on exit. For HLS, download an episode, turn on flight mode, play and seek from Downloads. The valid stream must show a decoded frame; the invalid stream must show a recoverable error.
- Report APK build, automated tests, emulator startup and physical-device acceptance separately.
