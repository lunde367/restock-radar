# Restock Radar

An Android app that will merge Pokémon TCG restock notifications from TrackaLacker, Facebook, X and Reddit into one alert.

## Stage 1: capture mode (this version)

Records the notifications those apps send, so we can learn their exact wording before writing the parsing.

- Turn on **Notification access** for Restock Radar from the app's first screen.
- Check the apps to capture. Facebook, X and Reddit are checked by default; TrackaLacker is checked automatically once it sends a notification.
- After a few days, tap **Share capture log** to send the log for analysis.

For apps that aren't checked, only the app's name and a notification count are kept.

## Building

Every push to `main` builds a test APK with GitHub Actions and attaches it to the `test-build` release as `restock-radar-test.apk`.

`app/debug.keystore` is a throwaway debug signing key, kept in the repo so each test build installs over the last one.

## Planned stages

1. Capture (this version)
2. Parse product, store, price and MSRP label; filter; merge duplicates; one alert per restock
3. Silence and dismiss the original notifications; rules screen (MSRP list, x%, stores, keywords)
