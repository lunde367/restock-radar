# Restock Radar

An Android app that will merge Pokémon TCG restock notifications from TrackaLacker, Facebook, X and Reddit into one alert.

## Stage 2: rules and alerts (this version)

Each notification from TrackaLacker, Reddit (r/PokemonRestocks), X (@PokemonRestocks), Discord (DropNotify) and the Twin Cities Facebook group is parsed into product, store, price and MSRP label, then:

- skipped if the store is eBay or TCGplayer, or the price is more than 10% over MSRP (your MSRP list first, otherwise the source's own label)
- merged with the same restock reported by another app within 10 minutes (one alert, updated with every source)
- kept quiet if the same product and store was reported in the last 24 hours, unless it's at least 5% cheaper
- sent as a ⏰ alert (its own notification category) if it's a drawing, queue or drop coming soon

Rules live in `Engine.kt` (`Rules`), parsing in `Parser.kt`, and `RulesTest.kt` checks both against real notification formats.

## Stage 1: capture mode

Records the notifications those apps send, so we can learn their exact wording before writing the parsing.

- Turn on **Notification access** for Restock Radar from the app's first screen.
- Check the apps to capture. Facebook, X and Reddit are checked by default; TrackaLacker is checked automatically once it sends a notification.
- After a few days, tap **Share capture log** to send the log for analysis.

For apps that aren't checked, only the app's name and a notification count are kept.

## Building

Every push to `main` builds a test APK with GitHub Actions and attaches it to the `test-build` release as `restock-radar-test.apk`.

`app/debug.keystore` is a throwaway debug signing key, kept in the repo so each test build installs over the last one.

## Planned stages

1. Capture (done)
2. Parse, filter, merge duplicates, one alert per restock (this version)
3. Silence and dismiss the original notifications; rules screen (MSRP list, x%, stores, keywords)
