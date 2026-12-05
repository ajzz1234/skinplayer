# SkinPlayer — Windows Media Player skins on Android

Runs real `.wmz` skins (built for Samsung Galaxy Z Fold 6, Android 17; minSdk 28).
Open this folder in **Android Studio (Ladybug or newer)**, let Gradle sync, press Run.

## Download (Android)

Get the ready-to-install APK from the **[Releases page](https://github.com/ajzz1234/skinplayer/releases/latest)**
(direct link: [SkinPlayer-1.0.apk](https://github.com/ajzz1234/skinplayer/releases/latest/download/SkinPlayer-1.0.apk)).
Open it on your phone and allow installing from your browser/files app when prompted.
Requires Android 9+ (`minSdk 28`); this is a debug-signed build. The source zip is on the same page.

## What the engine does
* Loads the skin's `.wms` definition and JScript file straight from the `.wmz` (nothing is converted).
* Every `<view>` is a window. The skin's own script decides which ones open (`theme.openView`) —
  Alienware Teleport's *Main / Playlist / EQ / Visuals / Info* and Batman Begins' extra views all work.
  Windows are stacked on screen (column in portrait, row in landscape); chips above the skin also
  open/close each window, and **Restart skin** appears once the skin closes itself.
* Buttons with normal / hover / pressed / disabled / sticky states, **animated GIF hovers**,
  button groups with colour-mapped hit areas, filmstrip sliders (volume / seek) read through their map images,
  sliders with thumbs, marquee text, tiled backgrounds, alignment (right / centre / stretch), transparency colour keys.
* Script features: `jscript:` load-time attributes, `wmpprop:` / `wmpenabled:` bindings, `X_onchange` events,
  player event handlers, timers, `moveTo` / `alphaBlendTo` animations with `onEndMove` / `onEndAlphaBlend`,
  `theme.savePreference` / `loadPreference` (persisted per skin), `theme.playSound` (skin WAV effects),
  `theme.openDialog` (Android file picker; the chosen file plays).
* Touch replaces the mouse: pressing a control fires `onMouseOver` + `onMouseDown`, releasing fires `onMouseUp` / `onClick` / `onMouseOut`.

## Added in this version
* **Equalizer:** the skin's 10 EQ sliders (31 Hz-16 kHz, -14..+14 dB) drive Android's real `Equalizer`, interpolated onto the device's bands; the SRS/enhanced button drives BassBoost + Virtualizer. Settings persist while the app runs.
* **Import from storage:** Skins tab -> *Import .wmz skins from SD card / storage* (multi-select). Imported skins are listed under "Imported skins".
* **Home-screen widget:** long-press home screen -> Widgets -> Skin Player. Resizable; shows the applied skin's main window. Android widgets can't run scripts or animate, so it is a snapshot re-rendered after every tap and when playback changes; taps are replayed on the skin (10x10 touch grid).
* **Floating player:** *Floating* chip on the Player tab (asks for "display over other apps" and notification permission). The main window runs live with all animations, drag it anywhere, drag the bottom-right dot to resize, tap the red x to close.

* **Streaming (Spotify, YouTube Music, JioSaavn, Apple/Amazon Music, Gaana, Wynk, any app with a media notification):**
  Stream tab -> grant *Notification access* once -> turn on "Control streaming apps from the skin" (or tap the *Streaming* chip on the Player tab).
  The streaming app keeps playing the audio; the skin shows its title/artist/status, and its play, pause, stop, next, previous, seek bar and volume control the app.
  Works in the widget and floating player too.

## Known limits
* Streaming: the audio comes from the other app, so this app's equalizer doesn't affect it; volume is the phone's media volume; shuffle/repeat and the playlist list aren't mirrored (the list shows the current song); seeking only works if the app allows it. No account login or API keys are involved (it uses Android's media-session system).
* The code could not be compiled in the build sandbox (Maven/Google hosts were blocked) — expect to fix a few compile errors on the first build.
* Balance has no audio effect; the visualization is a placeholder bar animation; video is not rendered.
* Playlist view lists your library (tap to play); column resizing, drag-sorting and editing are ignored.
* Window resizing / dragging is not supported (windows keep their designed size and are scaled to fit).
* Large GIF-heavy skins are memory hungry.
* Hardware keyboard events (`onKeyPress`) are not delivered.

## Layout
`skin/SkinPackage` zip + images · `skin/Wms` parser · `skin/SkinWindow` per-window engine ·
`skin/SkinRuntime` multi-window host + JS objects (`theme`, `player`, `mediacenter`) · `skin/SkinSound` effects ·
`player/PlayerController` Media3 wrapper · `catalog/` website skin list · `ui/` canvas.
