# Meret (መሬት)

An Android app for field teams who work where there is no network. It records where you walk,
saves places with a form and photos, and measures plots of land, in Amharic and English.

**Everything works with the network off.** Records are written to the phone first. The map is
drawn from a file on the phone, not from a server.

## What it does

- **Track:** records a walk with the screen off, survives a killed app or a restarted phone, and
  shows distance, time and height. GPS jumps are marked, never deleted.
- **Waypoints:** a place with a category, notes, a form and photos. A half-filled form is still
  there after the app was closed.
- **Measure:** tap the corners of a plot or walk its boundary. Area is computed on the WGS84
  ellipsoid and shown in hectares and timad (the size of a timad can be set).
- **Saved plots:** listed, drawn on the map, and shared as one GeoJSON file.
- **Offline map:** import a map pack from the phone's storage. Labels are in Amharic first.

**On a lost phone,** the records cannot be read without the phone itself: the database is encrypted
(SQLCipher, AES-256) with a key that stays in the Android Keystore. Photos are ordinary files in the
app's private storage and are **not** encrypted by Meret.

Not built yet: sync with a server. See [ROADMAP.md](ROADMAP.md).

## Build

Needs JDK 21 and the Android SDK.

```bash
cp local.properties.example local.properties   # Android Studio adds sdk.dir
./gradlew assembleDebug
./gradlew ktlintCheck detekt testDebugUnitTest :core:model:test :core:common:test :domain:test
```

A map pack comes from the «Map pack» workflow under Actions, or from [tools/](tools/README.md).

## How it is put together

Kotlin, Jetpack Compose, Room, Hilt and MapLibre, in small modules: `core/*` holds the model, database,
location and map code, `domain` the use cases, `feature/*` one screen group each. Start with
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), then [docs/LOCATION_ENGINE.md](docs/LOCATION_ENGINE.md) for
how a GPS track is filtered.

Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors, ODbL.
