# gdx-backend getting-started guide (the sdl3 backend)

English | **[中文](./getting-started.md)**

This guide starts from nothing: how to depend on it, the first window, configuration, IME, multiple windows, file dialogs,
the two audio stacks, native-image builds, differences from the official backend and troubleshooting.
For an overview see the [README](../README.en.md); for why each version changed what it changed see
[implementation-notes.md](./implementation-notes.md) (Chinese).

- [0. The one-minute version](#0-the-one-minute-version)
- [1. Prerequisites](#1-prerequisites)
- [2. The first window](#2-the-first-window)
- [3. Configuration](#3-configuration)
- [4. Input methods (IME)](#4-input-methods-ime)
- [5. Multiple windows](#5-multiple-windows)
- [6. File dialogs and drag-and-drop](#6-file-dialogs-and-drag-and-drop)
- [7. Non-continuous rendering and live resizing](#7-non-continuous-rendering-and-live-resizing)
- [8. Audio: OpenAL or SDL3](#8-audio-openal-or-sdl3)
- [9. Migrating from the official lwjgl3 backend](#9-migrating-from-the-official-lwjgl3-backend)
- [10. GraalVM native-image](#10-graalvm-native-image)
- [11. Differences from the official backend and known issues](#11-differences-from-the-official-backend-and-known-issues)
- [12. Troubleshooting](#12-troubleshooting)
- [13. Building from source and running the self-checks](#13-building-from-source-and-running-the-self-checks)

---

## 0. The one-minute version

```java
SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
config.setTitle("Hello SDL3");
config.setWindowedMode(960, 600);
new SDL3Application(new MyApplicationListener(), config);
```

`new SDL3Application(...)` blocks until the window is closed. `ApplicationListener`, `Gdx.*` and Scene2D work exactly as with the official lwjgl3 backend.

## 1. Prerequisites

- **JDK 25 or newer**. `sdl3`'s bytecode targets 25, and the FFM calls LWJGL 3.4 makes into native libraries also need a recent JDK.
- An ordinary Gradle project. A minimal `build.gradle`:

```groovy
plugins {
    id 'application'
}

repositories {
    mavenCentral()      // once the first release is out
    mavenLocal()        // until then: run ./gradlew :sdl3:publishToMavenLocal in this repository first
}

dependencies {
    implementation 'cn.pingyuanren:sdl3:0.2.14'       // check Central for the latest version
    implementation 'com.badlogicgames.gdx:gdx:1.14.2'

    // only if you use FreeType fonts (sdl3 itself does not need them)
    implementation 'com.badlogicgames.gdx:gdx-freetype:1.14.2'
    implementation 'com.badlogicgames.gdx:gdx-freetype-platform:1.14.2:natives-desktop'

    // ⚠️ Do not add com.badlogicgames.gdx:gdx-backend-lwjgl3, or anything else that pulls it in — the classes clash
}

application {
    mainClass = 'com.example.hello.Hello'
}

run {
    // LWJGL 3.4 calls native libraries through FFM; without this JDK 25 warns on every start and a future JDK will refuse to run
    jvmArgs '--enable-native-access=ALL-UNNAMED'
}
```

> The LWJGL natives for Windows / Linux / macOS (x64 and arm64) and libGDX's own natives are already runtime dependencies of `sdl3`,
> so you do not need to add `gdx-platform:natives-desktop`, `lwjgl::natives-windows` and so on yourself (the FreeType one above is its own).

## 2. The first window

```java
package com.example.hello;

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
        config.setInitialBackgroundColor(new com.badlogic.gdx.graphics.Color(0.09f, 0.10f, 0.12f, 1f));

        new SDL3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                Gdx.app.log("Hello", "GL " + Gdx.graphics.getGLVersion().getVersionString()
                        + ", window " + Gdx.graphics.getWidth() + "x" + Gdx.graphics.getHeight());
            }

            @Override
            public void render() {
                Gdx.gl20.glClearColor(0.09f, 0.10f, 0.12f, 1f);
                Gdx.gl20.glClear(GL20.GL_COLOR_BUFFER_BIT);
            }
        }, config);
    }
}
```

SDL creates the window, the context is OpenGL: `Gdx.gl20` is a `GL20` by default. For a core-profile GL30 / 31 / 32:

```java
config.useGL(SDL3ApplicationConfiguration.GLEmulation.GL32);
config.setGL30ContextVersion(3, 2);      // major / minor for GL30+; the default is 3.2
```

## 3. Configuration

`SDL3ApplicationConfiguration` extends `SDL3WindowConfiguration` (the window-level settings of the main window) and adds the application-level ones.
Names and meanings follow the official `Lwjgl3ApplicationConfiguration`; the tables below list the ones you are likely to need, the Javadoc in the sources has all of them.

### 3.1 Window level (`SDL3WindowConfiguration`; a second window uses the same class)

| Method | Default | Meaning |
|------|------|------|
| `setTitle(String)` | `""` | Window title |
| `setWindowedMode(int w, int h)` | 640×480 | Size in windowed mode (logical coordinates) |
| `setWindowPosition(int x, int y)` | system decides | Initial position (virtual-desktop coordinates across monitors) |
| `setResizable(boolean)` | `true` | Whether the border can be dragged to resize |
| `setDecorated(boolean)` | `true` | Title bar and frame on or off |
| `setMaximized(boolean)` | `false` | Start maximized |
| `setSizeLimits(int minW, int minH, int maxW, int maxH)` | unlimited | Min / max size, -1 for unlimited |
| `setInitialVisible(boolean)` | `true` | Whether the window is visible when created (the headless self-checks rely on it) |
| `setFullscreenMode(SDL3Graphics.SDL3DisplayMode)` | — | Start fullscreen in a given display mode |
| `setFullscreenDesktop(boolean)` | `false` | Start in "desktop fullscreen" (does not change the display mode) |
| `setWindowIcon(FileType, String... filePaths)` | — | Window icon; an RGBA8888 Pixmap or a PNG works best, no effect on macOS |
| `setWindowListener(SDL3WindowListener)` | — | Window event callbacks (section 5) |
| `setInitialBackgroundColor(Color)` | black | Clear color for the first two frames after the window is created |
| `setVSyncEnabled(boolean)` | `true` | Vertical sync |
| `setAutoIconify(boolean)` | `true` | A fullscreen window minimizes itself when it loses focus (matches GLFW's `GLFW_AUTO_ICONIFY`) |
| `useHdpiMode(HdpiMode)` | `Logical` | Whether coordinates are logical or physical pixels on HiDPI displays |

### 3.2 Application level (`SDL3ApplicationConfiguration`)

| Method | Default | Meaning |
|------|------|------|
| `useGL(GLEmulation)` | `GL20` | `GL20` / `GL30` / `GL31` / `GL32`; GL30 and up are core profile |
| `setGL30ContextVersion(int, int)` | 3.2 | Major / minor version for GL30+ |
| `setFramebufferConfig(r, g, b, a, depth, stencil, samples)` | 8888 / 16 / 0 / 0 | Framebuffer bit depths, depth, stencil, MSAA |
| `setTransparentFramebuffer(boolean)` | `false` | Transparent framebuffer |
| `setForegroundFPS(int)` | 0 (unlimited) | Target frame rate in the foreground; vsync takes precedence |
| `setIdleFPS(int)` | 60 | Frame rate while idle in non-continuous mode |
| `setPauseWhenMinimized(boolean)` | `true` | Call `pause()` when minimized |
| `setPauseWhenLostFocus(boolean)` | `false` | Call `pause()` when the window loses focus |
| `disableAudio(boolean)` | `false` | No audio at all |
| `setAudioApi(AudioApi)` | `OPENAL` | Which audio stack to use (section 8) |
| `setAudioConfig(int sources, int bufferSize, int bufferCount)` | 16 / 512 / 9 | Device parameters of the OpenAL stack |
| `setImeImplementedUi(ImeImplementedUi)` | `OS` | Who draws the IME user interface (section 4) |
| `setLiveResizeRendering(boolean)` | `false` | Keep drawing while the border is dragged (section 7) |
| `setPreferencesConfig(String dir, FileType)` | `.prefs/` / External | Where `Gdx.app.getPreferences()` stores its files |
| `enableGLDebugging(PrintStream)` | off | Print the driver's GL debug messages to this stream (needs GL43 / KHR_debug) |

> `setImeImplementedUi` has to be decided before SDL initializes, so it can only be set in the configuration: the backend applies it in its
> own constructor and it cannot be changed after the application has started.

### 3.3 System properties (startup arguments; they override the configuration)

| Property | Values | Meaning |
|------|------|------|
| `-Dsdl3.liveResize=` | `true` / `false` | Live rendering while resizing; overrides `setLiveResizeRendering` |
| `-Dsdl3.audio=` | `sdl` / `openal` | Which audio stack to use; overrides `setAudioApi`. An unknown value falls back to the configuration and logs a line |

### 3.4 Changing the window at runtime

These are not part of libGDX's `Graphics` interface, so cast to `SDL3Graphics` first (or get the `SDL3Window` from it):

```java
SDL3Graphics g = (SDL3Graphics) Gdx.graphics;

g.setAlwaysOnTop(true);            // always on top; isAlwaysOnTop()
g.setUndecorated(false);           // remove / restore the title bar and frame at runtime
g.setFullscreenDesktop(true);      // desktop fullscreen (keeps the display mode, switches fast)
int theme = g.getSystemTheme();    // system appearance: 0 unknown, 1 light, 2 dark

SDL3Window window = g.getWindow();
long handle = window.getWindowHandle();    // for Sdl3FileDialog
window.closeWindow();                       // close this window
```

SDL does emit an event when the system switches between light and dark, but this backend does not forward it: an application that wants to follow it polls `getSystemTheme()` every now and then.

## 4. Input methods (IME)

The default (`ImeImplementedUi.OS`) looks the same as the official GLFW backend: the system / the IME draws the pre-edit text and the candidate
window, and the application only receives committed characters (`keyTyped`). On Windows, SDL does not process composition messages in this mode, so no composition event is ever emitted.

To draw the pre-edit text yourself (for example at the caret): pick `COMPOSITION` in the configuration and hook a receiver:

```java
// before starting (configuration)
config.setImeImplementedUi(SDL3ApplicationConfiguration.ImeImplementedUi.COMPOSITION);

// after starting
if (Gdx.input instanceof SDL3Input sdl3Input) {
    // keep the candidate window next to the input position (logical coordinates, y down)
    sdl3Input.setTextInputRectangle(caretX, caretY, width, lineHeight);

    sdl3Input.setTextInputDelegate(new SDL3Input.Sdl3TextInputDelegate() {
        @Override
        public void onTextEditing(String composition, int start, int length) {
            preedit = composition == null ? "" : composition;   // the pre-edit text; start / length are the caret and selection, -1 for the whole run
        }
        // onTextInput needs nothing: committed text also arrives through keyTyped in the input processor, as usual
    });
}
```

- Call `setTextInputRectangle` again whenever the caret moves.
- **A candidate window drawn by the application** (`"composition,candidates"`, for exclusive fullscreen where the system UI is invisible) is not exposed yet: the backend does not forward SDL's candidate events.

Text input is always enabled (SDL's TEXT_INPUT events). There is no `Gdx.input.getTextInput()` "pop up a text field" dialog in this backend: it follows the libGDX contract and reports "cancelled" on the render thread, and logs a line the first time it is called. Applications that need a single-line input field draw their own (a Scene2D TextField will do).

## 5. Multiple windows

```java
SDL3Application app = (SDL3Application) Gdx.app;

SDL3WindowConfiguration config2 = new SDL3WindowConfiguration();
config2.setTitle("second");
config2.setWindowedMode(400, 300);
config2.setWindowListener(new SDL3WindowListener() {
    @Override public void created(SDL3Window window) { }
    @Override public void iconified(boolean isIconified) { }
    @Override public void maximized(boolean isMaximized) { }
    @Override public void focusLost() { }
    @Override public void focusGained() { }
    @Override public boolean closeRequested() { return true; }    // return false to keep the user from closing it
    @Override public void filesDropped(String[] files) { }        // files dropped onto this window
    @Override public void refreshRequested() { }
});

SDL3Window window2 = app.newWindow(anotherApplicationListener, config2);
```

- Each window has its own `Graphics` / `Input` / listener; GL contexts are shared (textures can be used across windows).
- While a window's callback runs, `Gdx.graphics` / `Gdx.input` / `Gdx.app` refer to that window (the backend switches them together with the context).
- `app.getWindows()` holds every window (the first one is the main window). The application exits when the **last** window is closed; if the main window closes while others are still open, it keeps running.
- All eight methods of the main window's `SDL3WindowListener` must be implemented (the interface has no defaults); leave the ones you do not need empty.

## 6. File dialogs and drag-and-drop

SDL has native file dialogs since 3.2; this backend wraps them into blocking calls:

```java
long handle = ((SDL3Graphics) Gdx.graphics).getWindow().getWindowHandle();

String open = Sdl3FileDialog.openFile(handle, "png", "jpg");                     // single selection; null when cancelled
List<String> many = Sdl3FileDialog.openFiles(handle, true,
        new Sdl3FileDialog.Filter("Images", "*.png"));                           // multi-selection
String save = Sdl3FileDialog.saveFile(handle, "untitled.md",
        new Sdl3FileDialog.Filter("Markdown", "*.md"));                          // with a default file name
String dir = Sdl3FileDialog.pickFolder(handle);                                  // pick a folder
```

- Call it on the **render thread** (in `render()`, or inside `Gdx.app.postRunnable(...)`): the main loop keeps pumping messages while the dialog is open.
- `Filter` is a `record Filter(String name, String pattern)`. SDL 3.4 validates patterns strictly: only `[a-zA-Z0-9_.-]` and a single `*`,
  and **`*.png;*.jpg` is not supported** — pass one `Filter` per extension.
- lwjgl-nfd is no longer needed.

Drag-and-drop goes through the window callback; no hook of your own:

```java
config.setWindowListener(new SDL3WindowListener() {
    // ... the other seven methods
    @Override
    public void filesDropped(String[] files) {
        for (String path : files) open(path);       // all files of one drop arrive together
    }
});
```

When the drag source offers plain text that happens to be the absolute path of an existing local file (some sources such as IDEA's project tree offer both), it is treated as a file too.

## 7. Non-continuous rendering and live resizing

**Non-continuous rendering** (saves power for tool-style applications): do not draw while nothing happens, draw once when asked.

```java
Gdx.graphics.setContinuousRendering(false);
// ... something changed:
Gdx.graphics.requestRendering();      // draw one frame
```

While idle the main loop waits in `SDL_WaitEventTimeout` instead of spinning; `setIdleFPS` caps the idle frame rate.

**Live rendering while resizing**: by default, exactly like the official GLFW backend, the picture freezes while the user drags the border to resize the window and refreshes the moment they let go. Turn it on to follow the drag:

```java
config.setLiveResizeRendering(true);          // or the startup argument -Dsdl3.liveResize=true (it takes precedence)
```

- To see whether it is on: the startup log has a line `resize watch 已挂上`, and `app.getLiveResizeFrames()` is the number of frames it has produced so far.
- **One rule for the application**: with it on, `resize` / `render` are called during the drag, and inside them **do not change window state**
  (toggle fullscreen, resize, maximize…) and **do not push SDL events** — SDL holds a non-reentrant lock while it dispatches these events, and
  re-entering on the same thread deadlocks. An exception thrown by the application in such a frame is only logged; it does not crash the process.

## 8. Audio: OpenAL or SDL3

```java
SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
config.setAudioApi(AudioApi.SDL);       // the default is OPENAL; -Dsdl3.audio=sdl|openal takes precedence
```

| | OpenAL (default) | SDL3 (since 0.2.11) |
|---|---|---|
| Relation to the official backend | the stack carried over verbatim | newly written, in `cn.pingyuanren.gdx.backends.sdl3.audio` |
| What gets loaded | OpenAL Soft | no OpenAL; one SDL logical device, opened when the first sound plays |
| Music decoding | a chunk per frame on the render thread, so music stutters when the main loop is stuck (dragging a window) | each Music decodes on its own thread and feeds an SDL stream, so it keeps playing while the main loop is stuck |
| WAV | 8 / 16-bit PCM, 32 / 64-bit float | PCM 8 / 16 / 24 / 32-bit, float 32 / 64-bit, A-law, mu-law, IMA ADPCM, MS ADPCM, WAVE_FORMAT_EXTENSIBLE |
| mp3 / ogg | JLayer / jorbis | JLayer / stb_vorbis |
| Where audio comes from | files | files, byte arrays, `ByteBuffer`, streams, raw PCM (the format is detected from the content) |
| `AudioDevice.pause()` | does nothing | really pauses |
| `AudioRecorder` | Java Sound | an SDL recording device |

libGDX's `Audio` / `Music` / `Sound` interfaces are the same on both sides, so existing code needs no change. The extra entry points on the SDL side:

```java
SdlAudio audio = (SdlAudio) Gdx.audio;                          // with SDL selected, Gdx.audio is an SdlAudio

Music fromBytes = audio.newMusic(bytes);                        // byte array
Music fromStream = audio.newMusic(inputStream);                 // read into memory once; can loop and seek afterwards
Music live = audio.newMusic(new AudioSource() {              // a fresh stream on every play (open() may throw, hence the anonymous class)
    @Override public InputStream open() throws Exception { return socket.getInputStream(); }
    @Override public String name() { return "network stream"; }
});
Sound raw = audio.newSoundFromPcm(shorts, 1, 22050);            // raw PCM

// the odd sound that has to go through the other stack
Music oldWay = audio.newMusic(bytes, AudioApi.OPENAL);
OpenALLwjgl3Audio openal = (OpenALLwjgl3Audio) ((SDL3Application) Gdx.app).getAudio(AudioApi.OPENAL);   // getAudio returns Audio, so cast it
```

If you build with native-image and do not want to ship OpenAL Soft, switch to the SDL stack (it does not load OpenAL).

## 9. Migrating from the official lwjgl3 backend

1. Replace `com.badlogicgames.gdx:gdx-backend-lwjgl3` with `cn.pingyuanren:sdl3`. **Do not depend on both**: this backend carries the GLFW-free
   classes of the official backend (`com.badlogic.gdx.backends.lwjgl3.*`, same package names), so having both clashes.
2. `Lwjgl3Application` / `Lwjgl3ApplicationConfiguration` → `SDL3Application` / `SDL3ApplicationConfiguration`.
3. Multiple windows: `Lwjgl3Window` / `Lwjgl3WindowConfiguration` / `Lwjgl3WindowListener` → `SDL3Window` / `SDL3WindowConfiguration` / `SDL3WindowListener`.
4. Places where you called GLFW yourself through `import org.lwjgl.glfw.*` have to change: everything GLFW did has a counterpart here (always-on-top,
   system appearance, cursor visibility…), and whatever is missing can be called directly through SDL with Java 25's FFM API.

`Gdx.*`, `ApplicationListener`, Scene2D, `gdx-freetype`, asset loading… stay as they are. Section 11 lists where behaviour differs.

## 10. GraalVM native-image

The backend was built with "can be compiled to a native executable" in mind: no AWT / Swing (so no `awt.dll`, `jawt.dll`), no JNI, no `java.desktop`.
But **this repository does not ship native-image metadata** — that belongs to the application. What gdx-md does can be copied:

1. **Collect**: run the application through its paces once with the tracing agent; on exit it writes the reflection / resource / JNI configuration:
   `-agentlib:native-image-agent=config-output-dir=<output directory>` (the run itself needs `--enable-native-access=ALL-UNNAMED`).
2. **Tidy up**: merge the result into the project's `META-INF/native-image/` (or point `-H:ConfigurationFileDirectories=` at it), and drop everything only the tools reach.
3. **Add the native downcall signatures the agent cannot see**: an SDL downcall is only recorded when it actually runs. The ones below are either
   only reached through user interaction or cannot be inferred by native-image; gdx-md writes them by hand (signatures copied from LWJGL's `nSDL_*` bindings):
   - `SDL_OpenURL`: `(jlong)->jboolean`
   - `SDL_SetWindowAlwaysOnTop`: `(jlong, jboolean)->void`; `SDL_GetSystemTheme`: `()->jint`
   - `SDL_HasClipboardData`: `(jlong)->jboolean`
   - with SDL audio there is a list of audio-device downcalls as well; the names are in the 0.2.11 entry of [implementation-notes.md](./implementation-notes.md)
4. **Build**: pass `-H:+ReportExceptionStackTraces` to `native-image` so failures come with a stack trace.

Do not trust a raw collection blindly: it also contains the reflection of the self-check and screenshot tools. Which downcalls each version added is recorded in [implementation-notes.md](./implementation-notes.md).

## 11. Differences from the official backend and known issues

**Platform limits** (not fixable):

- ANGLE (GLES over Metal on macOS) is not supported; the window icon has no effect on macOS (same as the official backend).
- SDL takes a single icon size: when `setWindowIcon(...)` gets several, the first one is used (the official GLFW version passes all of them and lets the system choose).

**Different behaviour**:

- `Gdx.input.getTextInput()` has no "pop up a text field" dialog: it follows the libGDX contract and reports "cancelled" on the render thread. The official version pops up a Swing dialog — which is exactly where AWT enters the build.
- `Gdx.net.openURI` goes through `SDL_OpenURL`, not `java.awt.Desktop`.
- The picture freezes while the window is resized by dragging its border by default (same as the official backend); live rendering can be turned on.
- Cursor visibility really is visibility: `SDL3Cursor.hideCursor() / showCursor() / isCursorVisible()`, and `SystemCursor.None` is fully supported.

**Known issues**:

- **A black flash when switching to fullscreen** (noticeable on a 4K 120Hz primary display; on a 4K 60Hz display or another 60Hz machine it is only a 45–65 ms hitch).
  It is a known SDL3 + OpenGL issue: what stalls is the first buffer swap after the switch, not the backend's call and not vsync. The investigation is described in the implementation notes.
  There is no clean workaround: not raising SDL's fullscreen flag and instead making a borderless window cover the display measured fine, but during that measurement the window had no focus for a few seconds, so the comparison is not clean
  (`-Dsdl3.fs=desktop` is a bisection switch left in for this issue, not a fix).
- Calling `setWindowedMode` while the window is not fullscreen waits the full 500 ms for a "left fullscreen" event that never comes. Not fixed.
- An application-drawn candidate window is not exposed yet; the system light / dark change is not forwarded as an event.

**Already aligned** (these used to differ, and do not any more): GL debug (`enableGLDebugging`), FORWARD_COMPATIBLE on GL30+, the `HdpiUtils.glViewport` resize,
the F1–F24 / lock / keypad key mappings, `autoIconify`, and the mouse button numbering (fixed in 0.2.2).

## 12. Troubleshooting

| Symptom | Most likely |
|------|--------|
| `UnsupportedClassVersionError` | The JDK is older than 25. Check `java -version`; the JDK Gradle uses has to be 25+ too |
| Crashes at startup, `Failed to load library` / natives not found in the log | The natives were excluded (the natives of `lwjgl`, `lwjgl-sdl`, `lwjgl-opengl`, `lwjgl-openal`, `lwjgl-stb` and `gdx` are all required) |
| Class clashes, `LinkageError`, baffling behaviour | The official `gdx-backend-lwjgl3` is on the classpath too (directly or through another dependency). Remove it |
| A wall of `WARNING: A restricted method in java.lang.System has been called` at startup | `--enable-native-access=ALL-UNNAMED` is missing |
| No pre-edit text while typing Chinese | That is the default (same as the GLFW version). To draw it yourself pick `COMPOSITION` in the configuration, see section 4 |
| The candidate window is far from the caret | `setTextInputRectangle` was not called, or was not updated after the caret moved |
| The context menu does not appear | Before 0.2.2 the mouse button numbering was wrong (right click arrived as middle). Upgrade |
| Copying a long article fails with `OutOfMemoryError: Out of stack space` | Fixed in 0.2.10. Upgrade |
| The UI does not refresh while the window is dragged | Turn on `setLiveResizeRendering(true)` |
| Music stutters while the window is dragged | An old problem of the OpenAL stack. Switch to `AudioApi.SDL` |
| A black flash entering fullscreen | The known issue in section 11 |
| A line in the startup log says `sdl3.audio=... 不认识` (unknown) | `-Dsdl3.audio` is misspelled; only `sdl` / `openal` are accepted |

## 13. Building from source and running the self-checks

```bash
./gradlew build                                # build everything
./gradlew :demo:run                            # the interactive demo (ESC quits, F11 fullscreen, N second window, C non-continuous rendering)
./gradlew :demo:run -Dsdl3.autoExitSeconds=5   # a smoke run that exits by itself after 5 seconds (a window does open)
```

Headless self-checks (hidden window, silent; `-PmainClass=` selects the check class):

```bash
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.LiveResizeSelfCheck   # live resizing, 53 checks, Windows only
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.MouseButtonSelfCheck  # mouse button mapping, 17 checks
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.DesktopFreeSelfCheck  # openURI / getTextInput, 13 checks
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.ImeSelfCheck          # the IME setting reached SDL
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.AudioSelfCheck         # audio, 132 checks (SDL's dummy driver)
./gradlew :sdl3:noDesktopCheck                # no AWT / Swing in the classes
```

Publishing to the local repository and to Maven Central: [publish-maven-central.md](./publish-maven-central.md) (Chinese).
