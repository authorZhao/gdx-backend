# 🎮 gdx-backend

English | **[中文](./README.md)**

> **Desktop backends for libGDX** — SDL3 takes care of windows, input and IME; rendering still goes through OpenGL.

- 🏠 Project home: <https://www.pingyuanren.cn>
- 💻 GitHub: <https://github.com/authorZhao/gdx-backend>
- 📦 Maven Central: `cn.pingyuanren:sdl3` (the namespace is verified through the domain `pingyuanren.cn`; **the first release has not been published yet** — until then use mavenLocal, see "Getting it")
- 🔓 Fully open source (MPL 2.0, commercial use allowed)

---

## 🤔 What is this

`gdx-backend` is a set of desktop backends for **libGDX**. It currently has one module, `sdl3`: **SDL3** takes over the desktop
window, the event loop, keyboard / mouse and the input method, while rendering keeps using LWJGL's OpenGL bindings.
Class names, configuration options and callback signatures follow the official `gdx-backend-lwjgl3`, so an existing libGDX
desktop project only has to swap its launcher class to run on this backend.

Why replace GLFW:

- **Input methods (IME)** 🈶: CJK input is the weak spot of the GLFW backend. SDL3 emits composition events natively
  (the pre-edit text while you type pinyin), so the application can draw them at the caret, and the candidate window follows the caret.
- **Complete window events** 🪟: multiple windows, files dropped onto a window, intercepting a close request, always-on-top,
  the system light / dark appearance… all native events, no workarounds.
- **No AWT / Swing** 🚫: two places in the official backend use `java.awt` / `javax.swing`, which drag `awt.dll`, `jawt.dll`
  and a string of `java.desktop` classes into a GraalVM `native-image` build. This backend has none of that, and
  `./gradlew :sdl3:noDesktopCheck` keeps it that way.
- **A second audio option** 🔊: besides the official OpenAL stack you can switch to SDL3's own audio devices
  (no OpenAL, and decoding does not run on the render thread).

It is a sibling of [bs-ui](https://github.com/authorZhao/bs-ui) — two repositories that do not depend on each other:
bs-ui is about *what the interface looks like* (Scene2D widgets), `gdx-backend` is about *the platform layer*
(windows, input, audio). Used together they make a pure-libGDX desktop application; either one also works on its own.

## 📊 Current status

**Usable, but still 0.x.** ✅

`sdl3` runs every day inside a real desktop application (gdx-md, see "Screenshots"): multiple windows, IME, GL negotiation,
non-continuous rendering, file dialogs, drag-and-drop and both audio stacks are all in use. The repository ships a set of
headless self-checks (hidden window, no sound) that exercise the critical paths against SDL's event queue and its dummy driver.

Not there yet: Linux / macOS have not been verified systematically; switching to fullscreen briefly goes black on some
high-refresh-rate displays (a known SDL3 + OpenGL issue, see "Differences from the official backend" in the getting-started guide).

## ✨ Features

### 🪟 Windows and events

- **Multiple windows**: `newWindow(listener, config)`, each with its own Graphics / Input; GL contexts are shared and events are routed by window id
- **Every window callback**: created, iconified, maximized, focus gained / lost, close requested (can be vetoed), files dropped, refresh requested
- **Every window property**: icon, position, min / max size, maximize / minimize / restore, focus, visibility, transparent framebuffer, fullscreen, title, vsync, always-on-top, undecorated
- **Live rendering while resizing** (optional): with the official GLFW backend the picture freezes while you drag the window border and refreshes when you let go; with `setLiveResizeRendering(true)` it follows the drag
- **Non-continuous rendering**: `setContinuousRendering(false)` + `requestRendering()`; when idle the main loop waits in `SDL_WaitEventTimeout` instead of spinning
- **Lifecycle**: pause when minimized, pause when unfocused (optional), idle FPS, foreground FPS

### ⌨️ Input and input methods

- **Input follows the official semantics**: queued event dispatch, key repeat, `isKeyPressed(ANY_KEY)`, justPressed, HiDPI coordinate scaling, catchKey
- **IME** 🈶: with `ImeImplementedUi.COMPOSITION`, SDL sends the pre-edit text to the application (`setTextInputDelegate`) while the candidate window stays with the system; `setTextInputRectangle` keeps the candidate window next to the caret
- **Native file dialogs**: `Sdl3FileDialog` (open / save / pick folder), so lwjgl-nfd is not needed
- **File drop**: `SDL3WindowListener.filesDropped(String[])` — all files of one drop arrive together
- **Cursor**: `SDL3Cursor.hideCursor() / showCursor() / isCursorVisible()`

### 🔊 Audio: two stacks, your choice

- **OpenAL (default)**: the stack carried over verbatim from the official backend; existing code needs no change
- **SDL3 audio** (since 0.2.11): `config.setAudioApi(AudioApi.SDL)`. OpenAL Soft is not loaded; each Music decodes on its own
  thread, so music keeps playing while the main loop is stuck (dragging a window); more WAV encodings are accepted;
  audio can come from bytes, streams or raw PCM, and the format (wav / mp3 / ogg) is detected from the content

### 🧱 Engineering

- **No AWT / Swing**: `noDesktopCheck` scans the compiled classes and fails the build if it finds any; it runs before publishing to mavenLocal or Maven Central
- **No dependency on the official backend jar**: the GLFW-free classes of `gdx-backend-lwjgl3` (GL forwarding, Files / Net / Preferences,
  the OpenAL audio stack) are copied at source level, marked `COPIED VERBATIM`, with their Apache 2.0 headers kept (details in [NOTICE](./NOTICE))
- **Friendly to GraalVM native-image**: no AWT, no JNI, every downcall signature is documented; gdx-md's native executable is built on it
- **Headless self-checks**: live resize 53 checks, mouse button mapping 17, openURI / text input 13, IME configuration, audio 132 / 151 (dummy / disk drivers, silent)

## ☕ Requirements

| | Requirement |
|------|------|
| ☕ **Java** | **JDK 25+** (to build *and* to run: the bytecode targets 25 and LWJGL 3.4's FFM needs a recent JDK) |
| 🎮 libGDX | 1.14.2 |
| 🪟 LWJGL | 3.4.3 (with the official SDL 3.4.14 bindings, `org.lwjgl:lwjgl-sdl`) |
| 🧱 Build tool | Gradle (the wrapper is in the repository) |

> ℹ️ When running on a JVM, pass `--enable-native-access=ALL-UNNAMED`: LWJGL 3.4 calls native libraries through FFM, and without it
> JDK 25 prints a "restricted methods" warning on every start — a future JDK will refuse to run.

## 📱 Platform support

| Platform | Status | Notes |
|------|:----:|------|
| 🪟 Windows | ✅ | Primary test platform (x64), where gdx-md runs every day; arm64 natives are included |
| 🐧 Linux | 🧪 | natives included (x64 / arm64), not systematically verified |
| 🍎 macOS | 🧪 | natives included (x64 / arm64), not verified; the window icon has no effect (same as the official backend); ANGLE is not supported |
| 🌐 Web / 🤖 Android / 🍎 iOS | ❌ | Out of scope — this is a desktop backend; other platforms keep using libGDX's official backends |

## 🖼️ Screenshots

> ⚠️ The screenshots below show **gdx-md**, a Markdown editor built on libGDX + bs-ui whose desktop build runs on the `sdl3` backend
> in this repository. **gdx-md is not open source (yet)** — it is shown here only to give you an idea of what a real application
> on this backend looks like.

Split view: the block holding the caret is shown as source, everything else is rendered (dark theme):

![gdx-md: split view, dark theme](docs/img/gdx-md-split-dark.png)

Light theme:

![gdx-md: light theme](docs/img/gdx-md-split-light.png)

Outline sidebar and tabs (a 3,000-word document):

![gdx-md: outline sidebar and tabs](docs/img/gdx-md-outline.png)

Tables and code blocks with a "copy" button:

![gdx-md: table and code block](docs/img/gdx-md-table-code.png)

A diagram card (Mermaid flowchart; switch between the picture and its source):

![gdx-md: Mermaid diagram](docs/img/gdx-md-diagram.png)

Reading mode:

![gdx-md: reading mode](docs/img/gdx-md-reading.png)

## 📦 Getting it

### From Maven Central (once the first release is out)

```groovy
repositories { mavenCentral() }

dependencies {
    implementation 'cn.pingyuanren:sdl3:0.2.13'   // check Central for the latest version
}
```

> 💡 The natives for Windows / Linux / macOS (x64 and arm64) come in as runtime dependencies, so this one line is enough.
> To ship natives for your platform only, exclude the other classifiers the [LWJGL way](https://www.lwjgl.org/customize).

### Until then: publish to your local Maven repository

```bash
git clone https://github.com/authorZhao/gdx-backend.git
cd gdx-backend
./gradlew :sdl3:publishToMavenLocal
```

```groovy
repositories { mavenLocal() }        // in your own build.gradle

dependencies {
    implementation 'cn.pingyuanren:sdl3:0.2.13-SNAPSHOT'
}
```

### Migrating from the official lwjgl3 backend (three steps)

1. **Swap the coordinates**: replace `com.badlogicgames.gdx:gdx-backend-lwjgl3` with `cn.pingyuanren:sdl3`.
   ⚠️ **Do not depend on both**: this repository carries the GLFW-free classes of the official backend (same package names), so having both clashes.
2. **Swap the launcher**: `Lwjgl3Application` / `Lwjgl3ApplicationConfiguration` → `SDL3Application` / `SDL3ApplicationConfiguration`.
3. **Swap the window classes** (only if you use multiple windows): `Lwjgl3Window` / `Lwjgl3WindowConfiguration` / `Lwjgl3WindowListener` → `SDL3Window` / `SDL3WindowConfiguration` / `SDL3WindowListener`.

Nothing else changes: `Gdx.*`, `ApplicationListener`, Scene2D, `gdx-freetype`… all work as before.

## 🚀 Quick start

The smallest window:

```java
import cn.pingyuanren.gdx.backends.sdl3.SDL3Application;
import cn.pingyuanren.gdx.backends.sdl3.SDL3ApplicationConfiguration;
import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;

public class Hello {
    public static void main(String[] args) {
        SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
        config.setTitle("Hello SDL3");
        config.setWindowedMode(960, 600);
        config.setVSyncEnabled(true);
        config.setLiveResizeRendering(true);     // keep drawing while the user drags the window border (optional)

        new SDL3Application(new ApplicationAdapter() {
            @Override
            public void render() {
                Gdx.gl20.glClearColor(0.09f, 0.10f, 0.12f, 1f);
                Gdx.gl20.glClear(GL20.GL_COLOR_BUFFER_BIT);
            }
        }, config);                              // blocks until the window is closed
    }
}
```

A few things only this backend offers:

```java
// IME: the application draws the pre-edit text itself (the candidate window stays with the system).
// This has to be decided before SDL initializes, so it goes into the configuration.
config.setImeImplementedUi(SDL3ApplicationConfiguration.ImeImplementedUi.COMPOSITION);

// Sound goes through SDL3's audio devices, OpenAL is not loaded (the default is still OpenAL)
config.setAudioApi(AudioApi.SDL);

// Open a second window
SDL3WindowConfiguration win2 = new SDL3WindowConfiguration();
win2.setTitle("second");
win2.setWindowedMode(400, 300);
((SDL3Application) Gdx.app).newWindow(listener, win2);

// Native file dialog (blocks until the user picks something)
String path = Sdl3FileDialog.openFile(((SDL3Graphics) Gdx.graphics).getWindow().getWindowHandle(), "png", "jpg");

// Always on top, and whether the system uses the dark appearance
// (neither is part of libGDX's Graphics interface, so cast to SDL3Graphics first)
SDL3Graphics g = (SDL3Graphics) Gdx.graphics;
g.setAlwaysOnTop(true);
int theme = g.getSystemTheme();                  // 0 unknown, 1 light, 2 dark
```

> 📚 Every configuration option, IME, multiple windows, drag-and-drop, the two audio stacks, notes for native-image builds and
> a troubleshooting list are in [docs/getting-started-en.md](./docs/getting-started-en.md)
> (Chinese version: [docs/getting-started.md](./docs/getting-started.md)). What changed in each version and why things are the way
> they are is in [docs/implementation-notes.md](./docs/implementation-notes.md) (Chinese).

## 🎮 Running the demo

```bash
git clone https://github.com/authorZhao/gdx-backend.git
cd gdx-backend
./gradlew :demo:run
```

In the demo window: `ESC` quits, `F11` toggles fullscreen, `N` opens a second window, `C` toggles continuous / non-continuous
rendering, `O` opens a file dialog, `B` toggles the window frame, `H` shows / hides the cursor. Type Chinese to try the IME and
drop files onto the window to see their paths. The panel in the top-left is a small Scene2D UI (button, slider, select box, text fields, drop target).

A smoke run that opens no window and exits by itself (5 seconds):

```bash
./gradlew :demo:run -Dsdl3.autoExitSeconds=5
```

## 🧱 Module layout

| Module | Coordinates | Responsibility |
|------|------|------|
| `sdl3` | `cn.pingyuanren:sdl3` | 🪟 **The backend**: `SDL3Application`, window / graphics / input / clipboard, `Sdl3FileDialog`, `audio` (both stacks); plus the classes copied from the official backend, `com.badlogic.gdx.backends.lwjgl3.*` |
| `demo` | — | 🎪 Test / demo program: the interactive demo and five headless self-checks |

## 🤝 Relationship with bs-ui

| | bs-ui | gdx-backend |
|---|---|---|
| What it covers | UI widgets (Bootstrap-style Scene2D controls, themes, fonts, charts) | The platform layer (windows, event loop, input, IME, audio) |
| Coordinates | `cn.pingyuanren:bs-ui-core` and friends | `cn.pingyuanren:sdl3` |
| Depends on | libGDX | libGDX + LWJGL (SDL3 / OpenGL / OpenAL / stb) |
| Depends on the other? | ❌ | ❌ |
| Desktop runs on | the official lwjgl3 backend, or this `sdl3` backend | — |
| License | MPL 2.0 | MPL 2.0 |

The two repositories are built the same way: the same namespace (`cn.pingyuanren`), the same publishing setup (`gradle/publish.gradle`),
the same MPL 2.0. To move a bs-ui application to SDL3, swap the launcher class for `SDL3Application` — no widget code changes.

## 🗺️ Roadmap

- 🐧 Run the self-checks on Linux and 🍎 macOS and turn the 🧪 in the platform table into ✅
- 🈶 Candidate window drawn by the application (`SDL_EVENT_TEXT_EDITING_CANDIDATES`, for exclusive fullscreen)
- 🖥️ Forward the system theme change as an event (today the application polls `getSystemTheme()` every now and then)
- 🧪 Feasibility of a Vulkan path (research in [docs/vulkan-analysis.md](./docs/vulkan-analysis.md), Chinese)

## 🙏 Acknowledgements

- **[libGDX](https://libgdx.com/)** — the cross-platform game engine this backend plugs into; its GLFW-free code is also where the copied classes come from 🎮
- **[LWJGL](https://www.lwjgl.org/)** — shipping official SDL3 bindings since 3.4, which saved generating bindings with FFM 🪟
- **[SDL](https://www.libsdl.org/)** — does the windows, events, IME, audio and file dialogs 🔧
- **[bs-ui](https://github.com/authorZhao/bs-ui)** — the UI library by the same author; gdx-md's interface is drawn with it, and its publishing setup is the template for this repository 🎨

Licenses of the copied code and of the dependencies are listed in [NOTICE](./NOTICE) and
[docs/attribution-and-licenses.md](./docs/attribution-and-licenses.md).

## 📄 License

This project is licensed under the **Mozilla Public License 2.0 (MPL 2.0)** 🔓: commercial use, modification and redistribution
are allowed, and it can be combined with proprietary / closed-source code (MPL is a file-level weak copyleft whose obligations
only cover `gdx-backend`'s own source files).

**The one core obligation**: if you **modify this project's source files** and distribute them (as source or in executable form),
those modified files must be made available under MPL 2.0. Unmodified files carry no open-source obligation.
Full text in [LICENSE](./LICENSE).

The 26 files copied from libGDX (`com.badlogic.gdx.backends.lwjgl3.*`) are **not** under the MPL: they are **Apache 2.0**,
and their copyright headers are kept as they were.
