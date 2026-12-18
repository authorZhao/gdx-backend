# gdx-backend 实现笔记

> 这份是 README 里放不下的详细笔记：功能面逐项说明、各个版本里查出来并修掉的问题、与官方后端的差异、
> 拖边框时实时出帧、两套音频、技术选型、构建和自检命令。概览和上手见 [README](../README.md)（[English](../README.en.md)）。
> 这里记的是"为什么是这样"；代码以后变了、这里没跟上的时候，以代码为准。版本号都指 `sdl3` 这个坐标的版本。

## 目录

- [已实现（对齐官方 gdx-backend-lwjgl3 功能面）](#已实现对齐官方-gdx-backend-lwjgl3-功能面)：多窗口、输入、窗口属性、GL 协商、非连续渲染、IME、文件对话框、拖放，以及 0.2.2 ～ 0.2.12 各版修掉的问题
- [与官方后端的已知差异](#与官方后端的已知差异仅剩平台限制项)
- [拖边框时实时出帧](#拖边框时实时出帧可选020-起)
- [音频：OpenAL 还是 SDL3](#音频openal-还是-sdl30211-起)
- [技术选型](#技术选型调研结论)
- [构建与自检](#构建)

## 已实现（对齐官方 gdx-backend-lwjgl3 功能面）

- **多窗口**：`newWindow(listener, config)`、每窗口独立 Graphics/Input/runnables、GL 上下文共享、事件按 windowID 路由、`makeCurrent` 切换 Gdx 静态
- **WindowListener 全回调**：created/iconified/maximized/focusGained/focusLost/closeRequested（可取消关闭）/filesDropped（拖放）/refreshRequested
- **输入层官方语义**：`InputEventQueue` 队列分发、key repeat、`isKeyPressed(ANY_KEY)`/justPressed、HdpiMode.Pixels 坐标缩放、catchKey
- **窗口属性全集**：icon、位置、最小/最大尺寸限制、maximize/minimize/restore/focus/visible、透明帧缓冲、`fullscreenMode`/桌面全屏、title、vsync（per-context）、
  置顶（`setAlwaysOnTop` / `isAlwaysOnTop`，0.2.4 起）、系统外观（`getSystemTheme`，0.2.4 起）
- **GL 版本协商**：GLEmulation GL20（最高兼容，实测 GL 4.6）/GL30/31/32（core profile，实测 3.2 core）、MSAA/深度模板位深、双清屏初始背景色、seamless cubemap 自动启用
- **非连续渲染**：`setContinuousRendering(false)` + `requestRendering()`，空闲用 `SDL_WaitEventTimeout` 等待（不空转）
- **生命周期**：pauseWhenMinimized/pauseWhenLostFocus、resetDeltaTime、idleFPS
- **IME 扩展**（SDL3 独有优势）：`SDL3Input.Sdl3TextInputDelegate`（组合输入事件上抛）、`setTextInputRectangle` 候选窗跟随。
  **组合事件要在 `config.setImeImplementedUi(ImeImplementedUi.COMPOSITION)` 下才有**（0.2.12 起；缺省的系统原生界面上 SDL 不发，见下面「0.2.12」）
- **文件对话框（SDL 3.2+ 原生）**：`Sdl3FileDialog`（open/save/pickFolder，异步回调转同步阻塞语义），可替代 lwjgl-nfd
- **文件拖放**：`SDL3WindowListener.filesDropped(String[])` 原生事件（无需 GLFW 版的 render 钩子 hack）；
  一次拖进来的几个文件一起给出（0.2.0 起，以前只给最后一个）。拖放源给的格式是"文本"、内容是一个存在的本地
  文件的绝对路径时也当文件（0.2.1 起：SDL 3.4 在 Windows 上收拖放时先取文本后取文件，IDEA 的项目树这类
  两种格式都给的来源，发来的是文本那种）
- **零 GLFW 拷贝复用**：官方后端的 GL20-32 转发、Files/Net/Preferences、OpenAL 音频栈（jlayer/jorbis 解码）已源码级拷贝（文件头标注 `COPIED VERBATIM`），不依赖官方后端 jar
- **鼠标键**：SDL 的键号（左=1 中=2 右=3）换成 libGDX 的 `Input.Buttons`（LEFT=0 RIGHT=1 MIDDLE=2）——**顺序不一样，得换算**。
  0.2.2 起才换算对：以前直接减一，真右键到了应用那儿成了 MIDDLE、中键成了 RIGHT（`isButtonPressed` 查的掩码位同样错位）。
  gdx-md 做右键菜单，真窗口里按右键没反应，查出来是这个。自检 `MouseButtonSelfCheck` 17 项盯着
- **不依赖 AWT / Swing（0.2.3 起）**：拿 native-image 打包的应用，exe 目录里跟着来了 `awt.dll`、`jawt.dll`、
  `javaaccessbridge.dll` 和一串 `java.desktop` 的类——gdx-md 的构建报告里查出来是后端两处带进来的（都是官方
  lwjgl3 后端原样搬过来的）：
  - `Gdx.net.openURI`（`Lwjgl3Net`）：Windows / mac 上走的是 `java.awt.Desktop` → 换成 **`SDL_OpenURL`**。
    写坏的地址（空的、带空格的）照样先挡掉、返回 false，不交给系统（Windows 拿坏地址去开会弹"你要如何打开这个东西"）。
    native-image 的元数据要有的下调签名是 `(jlong)->jboolean`。
  - `Gdx.input.getTextInput`（`SDL3Input`）：原来弹 Swing 的 `JOptionPane` → 去掉了。**这个后端没有"输文字的框"**，
    按 libGDX 的约定在渲染线程上回调"取消了"（下一帧）；第一次调会在日志里说一声。文字输入本来就走 SDL 的
    TEXT_INPUT 事件（一直开着），要单行输入框的应用自己画。
  - `./gradlew :sdl3:noDesktopCheck`：扫编译出来的 class 文件，有 `java.awt` / `javax.swing` 这些就直接失败；
    `publishToMavenLocal` 和 `check` 都依赖它，带 AWT 的包发不出去。
    不算的：`javax.sound.sampled`（`JavaSoundAudioRecorder`，官方的）也在 `java.desktop` 模块里，但它是 Java Sound，
    不带 `awt.dll`；不录音就走不到它。
  - 自检 `DesktopFreeSelfCheck` 13 项：坏地址返回 false 不抛异常、`getTextInput` 的回调（不当场调、在渲染线程上、
    是"取消"）。真打开一个地址默认不跑（会动浏览器），设环境变量 `SDL3_PROBE_OPEN_URL=地址` 才跑。
- **窗口置顶、系统外观（0.2.4 起）**：给 gdx-md 做视图菜单加的，都在 `SDL3Graphics` 上（底下是 `SDL3Window` 的同名方法）：
  - `setAlwaysOnTop(boolean)` / `isAlwaysOnTop()`：`SDL_SetWindowAlwaysOnTop`、窗口标志 `SDL_WINDOW_ALWAYS_ON_TOP`。
    以前只有创建窗口时的标志位（而且配置里没接出来），运行中切不了。
  - `getSystemTheme()`：`SDL_GetSystemTheme`，原样给 SDL 的值——0 = 认不出来，1 = 浅色，2 = 深色。系统切了外观 SDL 会发
    `SDL_EVENT_SYSTEM_THEME_CHANGED`，这个后端没往外转，要跟着变的应用隔一阵问一次就行。
  - 两条都是新的原生下调，拿 native-image 打包的应用要在元数据里登记签名：`(jlong, jboolean)->void`、`()->jint`。
- **已知问题：切全屏后黑一阵（主屏 4K 120Hz 上才明显；排查过，没修，为它加的改动都回退了）**：
  gdx-md 按 F11 进全屏，用户主屏（4K 120Hz）黑 300 毫秒上下，出全屏再黑一两回；同一台机器的副屏（4K 60Hz）和另一台 60Hz 的机器上
  只是换帧卡 45～66 毫秒，看不太出来。2026-12-03 量到的：
  - 后端这一下没问题：`SDL_SetWindowFullscreen` 加等"进 / 出全屏"事件一共 2～18 毫秒（出全屏最多 66 毫秒），回来时窗口已经是
    3840x2160，等的时候丢掉的尺寸消息 0 条。
  - 卡的是**之后第一次换帧（SwapBuffers）**：主屏上 300～350 毫秒；出全屏 230～290 毫秒，之后约 300 毫秒主线程还会被按住一次
    （有时在换帧里，有时在取事件的系统消息里）。画帧本身只要几毫秒。
  - 不是垂直同步：切之前把垂直同步关掉照样卡。把限帧从 60 调到 120，也没用（用户试的）。
  - 不是"窗口变大"：带边框的窗口拉到 3600x2000 不卡（帧间隔最长 17 毫秒）。
  - 是 **SDL 的全屏状态**带来的：不举 SDL 的全屏旗子、自己去掉边框把窗口铺满显示器（正好铺满、或者每边多 1 像素）就不卡
    （最长 18 毫秒）——不过这两项量的时候窗口有几秒没焦点，对照不算干净。
  用户查到这是 SDL3 + OpenGL 的已知问题。下一步：用户打算在"双屏都是 60Hz、1080p"的环境上再试一遍。
  完整的记录在 gdx-md（尚未开源）的 `docs/fullscreen-blackscreen-2026-12-03.md`。
  - **0.2.5～0.2.8 是这一晚的实验版**（切完同步交尺寸、计时日志、记帧、暂时关垂直同步、两种手动铺满），都没解决问题，
    **0.2.9 里全部回退了**：三个切全屏 / 改窗口大小的方法和提交 `84e1480` 里的一模一样。0.2.9 的代码和 0.2.4 只差版本号。
  - 顺带发现、没修的老毛病：窗口本来就不是全屏的时候调 `setWindowedMode`，会干等"出全屏"事件等满 500 毫秒
    （那个事件根本不会来）。gdx-md 平时不走这条路（只有出图工具走），所以没动。要修的话：调之前先看窗口标志里有没有全屏，没有就不等。
- **0.2.10：剪贴板放得下长文章了**（2026-12-06，gdx-md 报的"复制一篇大的、贴不进新建文档"）。`SDL3Clipboard.setContents` 以前调
  LWJGL 的 `SDL_SetClipboardText(CharSequence)`，那个重载把 UTF-8 编在 LWJGL 自己的线程栈上（`MemoryStack`，默认 64 KB），
  超过就 `OutOfMemoryError("Out of stack space")`——中文三字节一个字，两万字上下就到头。现在编在栈外、调完就放。读那一头本来没问题。
  顺带一句：LWJGL 3.4 里凡是带 `CharSequence` 的重载都走这块 64 KB 的栈，传可能很长的字符串时用 `ByteBuffer` 那个重载。
- **0.2.11：音频可以不走 OpenAL，走 SDL3 自己的音频设备**（2026-12-08）。`config.setAudioApi(AudioApi.SDL)`，系统属性 `-Dsdl3.audio=sdl|openal`
  优先于它。**缺省还是 OpenAL，和以前一模一样。** 切过去以后：
  - **不开 OpenAL**：不加载 OpenAL Soft。输出是 SDL 的音频流：重采样、格式转换、多路混合都是 SDL 原生做的。整个后端只开一个逻辑设备
    （32 位浮点、立体声、输出设备自己的采样率），所有流挂在它上面，到第一次出声才开。设备是系统缺省的那个，拔了耳机 SDL 自己挪。
  - **解码不占渲染线程**：老路的 Music 是每帧在渲染线程的 `audio.update()` 里解一块，主循环卡住（拖窗口）音乐就断。这边每条 Music
    是自己的线程解了往 SDL 的流里排，主循环卡着也照放；渲染线程只管发放完的回调。
  - **WAV 认的编码多了**：老路只认 8 / 16 位 PCM 和 32 / 64 位浮点，别的报"WAV files must be PCM"。这边 PCM 8 / 16 / 24 / 32 位、
    浮点 32 / 64 位、A-law、mu-law、IMA ADPCM、MS ADPCM、WAVE_FORMAT_EXTENSIBLE 都认（ADPCM 交给 `SDL_LoadWAV_IO` 解）。
    这些从字节数组走 OpenAL 那条路也认。mp3 还是 JLayer；ogg 换成 stb_vorbis（解码快、能直接定位、不占 2 MB 直接内存）。
  - **数据不一定是文件**：`SdlAudio.newMusic(byte[])`、`newSound(ByteBuffer)`、`newMusic(InputStream)`、`newSoundFromPcm(short[] / float[], 声道, 采样率)`，
    格式按内容认（wav / mp3 / ogg，应用可以 `AudioCodecs.register` 加自己的）。`AudioSource.of(Supplier, name)` 每次 play / 循环 / 定位
    重新取一条流（网络、管道）。`newMusic(FileHandle)` 改成第一次读进内存，以后播放、循环不再碰磁盘（64 MB 以上的照旧读文件）。
  - **一个声音一个声音地选**：`audio.newMusic(data, AudioApi.OPENAL)`、`audio.newSound(file, AudioApi.OPENAL)`、
    `((SDL3Application) Gdx.app).getAudio(AudioApi.SDL)`；另一条路第一次被点到的时候才起（走 OpenAL 的那条这时候才加载 OpenAL Soft）。
    起不来的那条（原生库不在）自动换另一条，再不行就不出声。
  - **AudioDevice**：排队的长度按时间算（不超过 100 毫秒；8000 Hz 单声道这种老路要排 288 毫秒才挡）；`pause() / resume()` 真管用
    （老路是空的）；设备半天不取数据的时候 `writeSamples` 直接返回，不把调用的人卡死。
  - **Sound**：同一个音效的几路由一个 Java 混音台混成一条流（音量、声像、音调都是"放着一半也能改"的），同时放的路数上限还是
    `audioDeviceSimultaneousSources`，满了把最早开始的让出去。同一帧里先后 `play()` 的几路一起出声。
  - **AudioRecorder** 走 SDL 的录音设备，不用 Java Sound 了。
  - 这条路里没有 FFM 上调（SDL 的音频线程不进 Java），拿 native-image 打包只要登记下调的签名。新用到的下调（签名照 LWJGL 的
    `nSDL_*` 绑定抄）：`SDL_InitSubSystem`、`SDL_QuitSubSystem`、`SDL_GetCurrentAudioDriver`、`SDL_GetAudioPlaybackDevices`、
    `SDL_GetAudioDeviceName`、`SDL_GetAudioDeviceFormat`、`SDL_OpenAudioDevice`、`SDL_CloseAudioDevice`、`SDL_CreateAudioStream`、
    `SDL_DestroyAudioStream`、`SDL_BindAudioStream`、`SDL_UnbindAudioStream`、`SDL_GetAudioStreamQueued`、`SDL_PutAudioStreamData`、
    `SDL_SetAudioStreamGain`、`SDL_ClearAudioStream`、`SDL_FlushAudioStream`、`SDL_OpenAudioDeviceStream`、`SDL_GetAudioStreamData`、
    `SDL_ResumeAudioStreamDevice`、`SDL_LoadWAV_IO`、`SDL_IOFromConstMem`、`SDL_free`、`SDL_DelayNS`；ogg 另有 stb 的
    `stb_vorbis_open_memory`、`stb_vorbis_get_info`、`stb_vorbis_get_samples_short_interleaved`、`stb_vorbis_seek`、
    `stb_vorbis_stream_length_in_samples`、`stb_vorbis_close`（老路给音效解 ogg 的时候本来就用着 stb）。
  - 实测记住的几件事（SDL 3.4.14）：`SDL_PutAudioStreamData` 不挡，排多少进多少，节奏得自己掌握；`spec.freq` 写 0 拿到的是 44100，
    不是设备的采样率；暂停用"从设备上解绑"，`SDL_PauseAudioStreamDevice` 暂的是整个逻辑设备；数据到头要 `SDL_FlushAudioStream`，
    最后几个采样才出得来；设备一回取一整个缓冲，流里排得比它少，缺的那截就是静音。
  - 自检 `AudioSelfCheck`（窗口隐藏、不出声）：SDL 的 dummy 驱动 132 项；disk 驱动 151 项，多出来的是把"本来该送到喇叭的采样"
    写进文件，核对音量、声像、混音、重采样、变调落到采样上对不对。用法见下面「构建」。验 OpenAL 那条路的时候要设 `ALSOFT_DRIVERS=null`。
  - 代码在 `cn.pingyuanren.gdx.backends.sdl3.audio`。COPIED VERBATIM 的文件只动了一处：`OpenALSound` 的两个 `setup` 从包级改成 `protected`
    （给字节数组来的 PCM 用），文件头里写了。
- **0.2.12：输入法的界面由谁画，设置值改对了**（2026-12-10，gdx-md 报的"打拼音看不到组字的过程，只能看到整词"）。
  `SDL3ApplicationConfiguration.ImeImplementedUi` 以前的值是 `"0" / "1" / "2"`，可 SDL 只认字串里有没有 `composition`、`candidates`
  两个词（`SDL_IME_IMPLEMENTED_UI` 的文档；源码 `src/video/windows/SDL_windowskeyboard.c` 的 `IME_Init`）：
  - **Windows 上 SDL 只有在设置里写了 `composition` 的时候才处理 `WM_IME_COMPOSITION`**，才发 TextEditing（组合中的文本）和上屏那一下的
    TextInput；不写就一条都不发，全交给系统 / 输入法自己的界面。所以以前应用里"把组字中的文本画在光标处"的代码从来没收到过事件，
    能看到什么全看输入法自己画了什么（微软拼音的候选窗里只有候选的词，没有打进去的拼音）。
  - 现在：`OS` / `SDL` / `APP` 都是 `"none"`（和以前的实际效果一样，系统原生；默认不变）；新加 **`COMPOSITION("composition")`**：
    应用自己画组字中的预编辑文本、候选窗还是系统的。`setTextInputDelegate` 接 `onTextEditing`。
  - 候选窗由应用画（`"composition,candidates"`，独占全屏下系统界面看不见的时候用）**还没接出来**：那个后端还没把
    `SDL_EVENT_TEXT_EDITING_CANDIDATES`（SDL 3.4 起）往上抛，所以没留这个值。
  - 自检 `ImeSelfCheck`（窗口隐藏）：配置真到了 SDL 手里（`SDL_GetHint`），缺省 `none`、选了 `COMPOSITION` 是 `composition`；
    往 SDL 的队列里塞组合、上屏事件，从 `Sdl3TextInputDelegate` 收到的文字、光标位置原样，上屏的字同时从 `keyTyped` 进输入处理器。
    `./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.ImeSelfCheck`，加 `-Dsdl3.imeCheck=composition` 换成后一种。
  - 这个设置得在 SDL_Init 以前给，后端在自己的构造函数里设；应用启动以后改不了。
  - 真输入法里的效果要人在机器前看（主机上还没验）；分析和 gdx-md 那头的改动见 gdx-md 的 `docs/ime-pinyin.md`。
- **0.2.13：开源准备，没有功能改动**（2026-12-16）。
  - 自己写的 45 个源文件补了 MPL 2.0 的许可头；从 libGDX 拷来的 26 个保持 Apache 头（明细在 `NOTICE`）。
  - 根目录多了 `LICENSE`、`NOTICE`、中英文的 README 和上手文档；这份笔记就是从原来的 README 里挪出来的。
  - 发布到 Maven Central 的配置（`gradle/publish.gradle`、`deploy/publish-central.sh`），见 [publish-maven-central.md](./publish-maven-central.md)。
  - demo 的 `-XX:ErrorFile` 从写死的 `J:/…` 改成自己的 build 目录（以前那台机器的路径）。
  - 为什么从 0.2.12 升一号：代码动过（"代码有动就升级"）。
- **0.2.14：第一次正式发到 Maven Central**（2026-12-19）。没有功能改动，代码和 0.2.13 一样。
  - 发的只有 `cn.pingyuanren:sdl3` 这一个坐标。javadoc 包里不带 JDK 自带的网页字体（24 个 DejaVu 的 woff / woff2，约 4 MB），文档网页用浏览器默认字体；整包 0.8 MB（主 jar 224 KB、sources 162 KB、javadoc 464 KB）。
  - 为什么是 0.2.14：0.2.13 只做了开源准备、没有发出去，号跳过了。
- **发布到本机仓库**：`./gradlew :sdl3:publishToMavenLocal` → `cn.pingyuanren:sdl3:0.2.13-SNAPSHOT`（消费方示例：java-decompile 项目的 `gdx-sdl3` 模块）。发到 Maven Central 见 [publish-maven-central.md](./publish-maven-central.md)。

## 与官方后端的已知差异（仅剩平台限制项）

- ANGLE（macOS Metal GLES）不支持；macOS 窗口图标无效（与官方一致）
- SDL3 为单图标 API（官方 GLFW 接受多尺寸数组由系统挑选；`setIcon` 取首个尺寸）
- GL debug（`enableGLDebugging`）、GL30+ FORWARD_COMPATIBLE、`HdpiUtils.glViewport` resize、
  F1-F24/锁键/小键盘边角键映射均已对齐官方

> - **拖动 resize 语义**：默认与官方 GLFW 后端一致——拖动中画面冻结（Windows 模态循环阻塞主循环），
>   松手后由 RESIZED 同步处理（`renderOnResize`）立即精确刷新。打开 `setLiveResizeRendering(true)`
>   后拖动过程中画面实时跟随，见下面"拖边框时实时出帧"。
>   以前这里记的"wndproc 子类化（FFM 直调 user32）"并不在代码里；event watch / 消息钩子两条废弃
>   理由也不成立，更正见 [docs/sdl3-vs-glfw.md](sdl3-vs-glfw.md) 第 2、5 节。
> - **SDL_Event 尺寸复核（2026-11-26，升 LWJGL 3.4.3 时 3.4.1 / 3.4.3 各实测一次）**：SDL 3.4 的
>   `SDL_Event` 是自带 `Uint8 padding[128]` 的 union；绑定 `SDL_Event.SIZEOF` = 128，用哨兵法量 natives DLL
>   的 `SDL_PollEvent` 也恰好写 128 字节——**绑定与 DLL 一致，不存在尺寸偏差**。早期 0xc0000374 堆损坏
>   （当时归因为越界写）的真实根因未确认（可能来自 SDL 3.4.1 预发布版自身）；后端三处 SDL_Event 分配保留
>   +128 余量，仅作防御。
> - 光标可见性用 SDL3 真实 API（`SDL_ShowCursor`/`SDL_HideCursor` 在 SDL3 中是设置函数而非
>   SDL2 查询语义，`SDL_CursorVisible()` 为查询），`SystemCursor.None` 完整支持；另提供
>   `SDL3Cursor.hideCursor()/showCursor()/isCursorVisible()` 公共 API。
> - `autoIconify` 已模拟（FOCUS_LOST + 全屏 → 自动最小化，对齐 `GLFW_AUTO_ICONIFY`）。
> - **resize 刷新**：RESIZED 事件同步处理（立即更新帧缓冲/viewport + 渲染一帧），松手即刷新；
>   开着实时出帧时拖动过程中也跟随。官方 GLFW 后端拖动 resize 时画面冻结到松手。
> - **主循环里没接住的异常**会原样抛回 `SDL3Application` 的调用方（0.2.0 起；以前清理做两遍、
>   同一块 native 内存释放两次，进程无声地死掉，看不到异常栈）。
> - 若遇到 LWJGL 绑定缺失的 SDL 函数，可用 Java 25 FFM 直调
>   （`SDL.getLibrary().getFunctionAddress` + Linker；JVM 需 `--enable-native-access`）。

## 拖边框时实时出帧（可选，0.2.0 起）

```java
config.setLiveResizeRendering(true);   // 或者启动参数 -Dsdl3.liveResize=true（它优先于配置）
```

- **做法**：`SDL_AddEventWatch` 挂一个事件监视器。Windows 上窗口消息全是主线程在 SDL 的事件泵里处理的，
  拖边框的模态循环也发生在那里（主循环卡在 `SDL_PollEvent` 里出不来），所以缩放消息一到，监视器里
  直接出一帧。SDL 的头文件写明 EXPOSED 保证在主线程上来、就该在监视器里重画；进了模态循环 SDL 还会
  每约 10ms 发一个 `data1=1` 的 EXPOSED 当心跳。
- **只在这几种情况下出帧**：主线程上、主循环正在取事件的调用里、事件是 RESIZED / PIXEL_SIZE_CHANGED /
  心跳 EXPOSED、窗口不是全屏、没在程序性改窗口（`setWatchSuppressed`）。应用自己调 SDL 改窗口时事件
  也经过监视器，但那时不出帧，照旧由主循环随后处理。
- **拖住不动、只移动窗口**：尺寸没变就不出帧；缩放停下来 300ms 之后心跳也不再出帧。
- **应用要守的一条**：开着它时 `resize` / `render` 会在拖动过程中被调，里面不要改窗口状态（切全屏、
  `SDL_SetWindowSize`、最大化……）、不要推 SDL 事件——SDL 派发监视器时拿着一把不可重入的锁，同线程
  再进一次就是死锁。这一帧里应用抛的异常只打日志，不带崩进程。
- **看它开没开**：启动日志里有一行 `resize watch 已挂上`；`SDL3Application.getLiveResizeFrames()` 是
  它到目前为止出的帧数。
- **自检**：`./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.LiveResizeSelfCheck`
  （隐藏窗口，只在 Windows 上跑，53 项）。它用另一条线程调 `SetWindowPos` 造缩放消息，把"主循环卡在
  事件泵里的时候缩放"这条路原样走一遍，顺带验开关、系统属性覆盖、异常处理和收尾。真拖起来黑不黑它
  造不出来，得人拖。

## 音频：OpenAL 还是 SDL3（0.2.11 起）

```java
import cn.pingyuanren.gdx.backends.sdl3.audio.AudioApi;
import cn.pingyuanren.gdx.backends.sdl3.audio.AudioSource;
import cn.pingyuanren.gdx.backends.sdl3.audio.SdlAudio;

SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
config.setAudioApi(AudioApi.SDL);       // 缺省 OPENAL（和以前一样）；-Dsdl3.audio=sdl|openal 优先于它

// 走 SDL 的时候 Gdx.audio 是 SdlAudio；libGDX 的 Audio 接口照常用
SdlAudio audio = (SdlAudio) Gdx.audio;
Sound hit = audio.newSound(Gdx.files.internal("sounds/hit.wav"));
Music bgm = audio.newMusic(Gdx.files.internal("music/bgm.mp3"));   // 第一次读进内存，以后不再读磁盘

// 数据不一定是文件：字节数组、ByteBuffer、流；格式按内容认（wav / mp3 / ogg）
Music fromBytes = audio.newMusic(bytes);
Sound fromBuffer = audio.newSound(byteBuffer);
Music fromStream = audio.newMusic(inputStream);                     // 第一次读到内存里，之后可以循环、定位
Music live = audio.newMusic(new AudioSource() {                        // 每次 play 重新取
    @Override public InputStream open() throws Exception { return socket.getInputStream(); }
    @Override public String name() { return "网络流"; }
});
// （`AudioSource.of(Supplier, String)` 也在，但 Supplier 里不能抛受检异常，开网络流这种会抛的用上面这种写法）
Sound raw = audio.newSoundFromPcm(shorts, 1, 22050);                // 现成的 PCM

// 个别声音非要走另一条路
Music oldWay = audio.newMusic(bytes, AudioApi.OPENAL);
OpenALLwjgl3Audio openal = (OpenALLwjgl3Audio) ((SDL3Application) Gdx.app).getAudio(AudioApi.OPENAL);   // getAudio 返回的是 Audio，要转一下；缺省走 OpenAL 的时候反过来要 SDL 的也是这个写法
```

- 走 SDL 的那条不加载 OpenAL Soft；切过去以后 `OpenALLwjgl3Audio` 那几个类照样能用（点了名才起）。
- 老代码不改一行还是走 OpenAL：`Gdx.audio` 的类型、行为都和 0.2.10 一样。
- 这条路里 `Music` 的解码在它自己的线程上，渲染线程每一帧只管发放完的回调（和老路一样在渲染线程上调）。

## 技术选型（调研结论）

- **无需自行用 Java FFM 生成 SDL3 绑定**：LWJGL 3.4.0（2026-01-18）起官方自带
  SDL 3 绑定（`org.lwjgl:lwjgl-sdl`，包 `org.lwjgl.sdl`）；当前用 **LWJGL 3.4.3**（2026-08-23），内置 SDL **3.4.14** 正式版
  （3.4.1 内置的是 SDL 3.4.1 预发布版）。
- LWJGL 3.4.x 在 JDK 25+ 默认启用 FFM 后端（无 JNI / sun.misc.Unsafe）。
- libgdx 版本：1.14.2。
- 核心动机之一：SDL3 原生提供 IME 组合输入事件（`SDL_TextEditingEvent` /
  `SDL_TextInputEvent` / `SDL_SetTextInputProperties`），弥补 GLFW/libgdx 桌面后端
  CJK 输入体验的短板。

完整调研见 [docs/sdl3-research.md](sdl3-research.md)。

## 构建

```bash
./gradlew build                                # 全模块构建
./gradlew :demo:run                            # 交互 demo（ESC 退出，F11 全屏，N 开第二窗口，C 切非连续渲染）
./gradlew :demo:run -Dsdl3.gl=32               # GL32 core 上下文模式
./gradlew :demo:run -Dsdl3.autoExitSeconds=5   # 无头冒烟：5 秒自动退出
./gradlew :demo:run -Dsdl3.liveResize=false    # 关掉"拖边框时实时出帧"做对比（demo 里默认是开的）
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.LiveResizeSelfCheck   # 实时出帧的无头自检（53 项）
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.MouseButtonSelfCheck  # 鼠标键映射的无头自检（17 项）：往 SDL 队列里塞五个键的按下 / 松开
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.DesktopFreeSelfCheck  # openURI / getTextInput 的无头自检（13 项）；真打开地址要设环境变量 SDL3_PROBE_OPEN_URL
./gradlew :sdl3:noDesktopCheck           # class 里不许有 AWT / Swing（发到 mavenLocal 之前自动跑）
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.AudioSelfCheck              # 音频的无头自检（不出声；SDL 的 dummy 驱动）
SDL_AUDIODRIVER=disk SDL_AUDIO_DISK_OUTPUT_FILE=build/audio-selfcheck.raw ALSOFT_DRIVERS=null \
  ./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.AudioSelfCheck              # 再把该送到喇叭的采样写进文件核对（也不出声）
```

要求 JDK 25+（与 bs-ui 桌面模块一致）。
