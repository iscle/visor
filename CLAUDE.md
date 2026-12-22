# Visor

Android client for Meta's glasses. The phone speaks the glasses' protocol over Bluetooth (LE L2CAP,
RFCOMM) and Wi-Fi Direct. It talks to Meta to log in and take ownership during setup, and to fetch
the frame style and language packs. Works on real glasses as of 2026-10-05.

## Layout

One module, `app`, split by package. `presentation` and `data` both depend on `domain`, never on each other.

- `domain`: models, repository interfaces (`repository/`), use cases (`usecase/`), the Bloks login engine (`login/`). No Android APIs; text is an
  `R.string` id at most.
- `data`: what implements the interfaces.
  - `glasses/protocol`: wire format, ciphers, handshake messages.
  - `glasses/transport`: LE L2CAP, RFCOMM and TCP byte pipes, and the wire log.
  - `glasses/session`: the link: handshake, channel mux, reconnect ladder.
  - `glasses/connection`: `DefaultGlassesRepository` (the connection), svc100 canary, svc28 device status.
  - `glasses/settings`: glasses settings over svc31 and RLDrive (svc33), the catalogue `settings_ui.json`, contacts.
  - `link`, `pairs`: Classic bond and Wi-Fi Direct links; which pairs there are, how they look, when last seen, their
    battery over time (svc69, adaptive charging on svc11038) and where they were left (find my, svc11029).
  - `identity`: owner key store, svc36 trust, the sealer, Meta tokens (`token/`), change owner (`provision/`).
    `account` is the Meta login built on it, `setup` the first run.
  - `media`: airship (svc20) file receiver, the svc18 capture list, developing photos and videos, and `DefaultGlassesConfigRepository`
    (MobileConfig flags read from a bug report, written back as mctables on airship `mobileconfig`).
    `DefaultAutoCaptureRepository` starts the glasses' own with svc28 intents and answers svc1998. `gallery` is the phone's side of it, `live` the Live view and its outputs.
  - `reminders`: kept on the phone, rung by AlarmManager, sent with the timers on svc53210 and copied to Meta.
  - `assistant`: plays Meta's server on svc15 (ev57 in, VARM out) with the user's own model. `svc15` holds its parts and
    the link's one owner, `api` the providers' JSON, `mcp` the tool servers. Voice notes are svc201 (the glasses' state and end, the audio on svc15
    after a 6103), written down by the phone's recogniser and summed up by that model.
  - `display`, `maps`, `notifications`, `webapps`, `toolkit`, `internet`: what the Display shows and asks for.
  - `http`: the app's one OkHttp client, which every other is made from, and event streams.
  - `features`, `language`, `band`, `phone`, `kit`, `developer`: gates and hearing, language packs, the Neural Band, the
    phone's own abilities, the kit for other apps, intents and the local door.
  - `storage`: the saved settings. See below.
  - `preferences` (pins, Visor's own toggles), `backup`, `update`, `log` and `diagnostics` (the event log, its export
    and logcat), `outside` (what the widget and tile show), `components` (entry's classes by name), `coroutines`.
- `presentation`: one package per feature: the screen, its `ViewModel`, and the `UiState` it shows. Screens call their
  ViewModel, never a repository. `navigation/VisorNav` is the way in, `theme` the colours and type.
- `di`: Hilt: what is built how, and which class stands behind which interface.
- `util`: small helpers without state, for `data` and `presentation` alike. `uiState()` joins flows into a `UiState`.
  JSON (`VisorJson`, the `Loose…` types) is in `domain/util`.
- `entry`: what Android starts, the outermost layer: services, receivers, the widget, the tile, the sheets over other apps.
  Keep new ones thin: screens go to `presentation`, work to `data`. Phones hold on to these class names (notification
  access, a placed widget or tile), so don't rename them lightly.

A use case class only where there is logic to hold: no pass-throughs. A repository's implementation is
`DefaultXRepository`, for its interface `XRepository`.

## Settings and JSON

- Settings live in three DataStore files: `Shelf.SETTINGS`, `PAIRS` and `SECRETS` (sealed). A class asks `Stores` for its
  part, a `@Serializable` class with defaults, and is its only owner. `PerPair` gives each pair its own. Keys, tokens
  and whatever lets someone in go to `SECRETS`.
- A renamed field or part is a setting lost: keep the name, or give it a `@SerialName`.
- JSON is read into `@Serializable` classes with `VisorJson`. Where a server or a file may send anything, a `Loose…` type makes a
  bad entry cost only itself.

## Protobuf

- The glasses' messages are in `app/src/main/proto`, compiled by protoc into `data.proto.*`: lite classes with Kotlin
  builders, used only in `data` and debug code. What a field means on the wire is said there.
- `com/` holds Meta's own messages, whole, with the names, numbers and types its app has: keep them, whatever the style.
  The files outside it are ours, for what the app does not have. `docs/proto` has the rest of Meta's, not compiled.
- Trailing comments say what the app does not tell: `name ours` (a oneof member's name is lost), `enum, values not known`
  (so an `int32`), `enum matched by name` (a good guess), `default ours`, `firmware only` (from the glasses' software).
- `uint32` is a signed `Int` in Kotlin: `toUInt()` before comparing or printing.
- Text is not checked for UTF-8 (`utf8_validation = NONE`): bad text must not cost the whole message.
- A release build drops the messages nothing uses (`proguard-rules.pro`); R8 changes nothing else.
- Presence counts: a field set to 0 is sent, one left unset is not, and the glasses tell them apart.
- `parseFrom` throws on a cut or broken message, a broken sub-message included. Bytes that may be something else are `bytes`.
- Not protobuf: the DataX framing, Thrift (`Thrift.kt`), the maps stream (`Constellation.kt`), FlatBuffers.
- FlatBuffers: the schemas are in `app/src/main/flatbuffers`, the classes flatc makes of them in `app/src/main/java`.
  Don't edit those; `capture.fbs` has the command.

## Working on it

- `reference/lensbreak`, a snapshot of the desktop Python client, already does most of what
  this app needs. Look there first; the protocol write-ups are in `../visor-site/src/content/protocol`
  (visor.macedonga.com/protocol), the only copy. The wiki is retired.
- The glasses are the last word: what touches the link is tried on hardware. `./gradlew :app:testDebugUnitTest` pins the
  wire format, storage, backup and the object graph; run it before and after a change. Test what a change could break,
  not for coverage.
- Bytes and JSON are compared with `app/src/test/resources` (`recorded.txt`, `golden/`). After a wanted change, run the
  tests with `VISOR_RECORD_GOLDEN=1` and `--rerun` to write the JSON ones again, and read the diff.
- Keep it small: short comments, no planning documents.
- No backend, analytics or crash reporting.

## Protocol traps

- EndLinkSetup UUIDs must be RFC 4122 v4: `(b[6] & 0xf0) == 0x40`, `(b[8] & 0xc0) == 0x80`.
  Otherwise the glasses tear the channel down silently.
- Only the opening frame carries service id and message type. Continuations report 0 and are padded.
- The channel registry keys on the originator bit (high bit of the channel id).
- A key hint's salt says its own length: the high nibble of its first byte is the length minus one (3 for four
  bytes). With a random first byte the Display matches no key, and svc151 answers error 2.
- Framing is `4 + length`, not `header_len + length`.
- A block-aligned frame gets no pad. A whole block of `0xD0` after it makes a Gen 1 on firmware 109 drop the link.
- Trust is signed with `NONEwithECDSA` over a prehashed digest, coordinates fixed at 32 bytes,
  `s` low-half. Any mistake shows up as `0x1043 INVALID_APP_IDENTITY`.
- Airship: accepting a file (or refusing it) must end with a drop on type 7, or the glasses'
  send queue stalls behind it.
- DataX OK on the wire is status 0. 0x1000 is svc36's own result; sent as OK, it made the Display's
  image loader retry every image. The glasses' EndLinkSetup is answered with 0 too: their link setup
  takes any other status as an error.
- DataX tag 4 is an out-of-band message type, not a close. A close is a service tag of 0.
- Replies on a channel the glasses opened go on `DataXConnection.mirror`. Replies on a channel Visor
  opened keep the originator bit.

Display:

- svc28 device state comes wrapped in HNDeviceState `{1: stateCommon}`. Unwrapped as a plain
  DeviceState, the battery reads 0%.
- svc41108: the Display takes the phone's internet state only on a channel the phone opens. Until
  then its apps stay off the phone's internet.
- svc26 must be opened with a type 3 on every connection, or every share fails ("No remote
  channel at identifier: MWA"). Meta's app sends its sharing version in it, 2.0.
- svc70 folder names are lowercase. With "SENT" a sent text reloads as still sending.
- A text notification needs app id `com.android.sms`, provider 3 and the SMS thread id, or the
  Messages app drops it.
- Captions and translation turn on only through a svc29 pack install and FEATURE_CHANGE. The same
  pack on airship `language_resource` turns nothing on.
- Each Meta `/login` exchange ends the older sessions. Keep one token per run.
- With an Android phone the music screen ignores AVRCP cover art. The cover comes only over svc9012.
- The Phone app's recent calls wait on svc70 type 11, once per provider. svc11006 does not fill them.

## Build

JDK from Android Studio, SDK `platforms/android-37.1`. Versions only in `gradle/libs.versions.toml`.

    ./gradlew :app:assembleDebug
    adb install -r app/build/outputs/apk/debug/app-debug.apk

Releases: push a tag `vX.Y.Z`. `.github/workflows/release.yml` builds the APK, signs it with the key in the repo
secrets and publishes it. Run it by hand for a draft. A release key never goes in the repo.

Emulator: the `medium_phone` AVD. Close it when done. Debug builds write every Bluetooth frame
to `files/wire.log`: `adb exec-out run-as com.macedonga.visor cat files/wire.log` (`adb shell` mangles binary).
