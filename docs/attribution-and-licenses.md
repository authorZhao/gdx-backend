# 归属与许可证（给使用者）

## 1. gdx-backend 自身

gdx-backend（`sdl3` 模块里 `cn.pingyuanren.gdx.backends.sdl3.*` 这些自己写的源文件）基于
**Mozilla Public License 2.0（MPL 2.0）**，可商用、修改、再分发，并可与私有 / 闭源代码组合
（MPL 是文件级弱 copyleft，义务只覆盖本项目的源文件）。

**唯一核心义务**：如果你**修改了本项目的源文件**并对外分发（源码或可执行形式），
这些被修改的文件必须以 MPL 2.0 提供源码；未修改的文件无开源义务。

### 怎么合规

- 只**原样使用**（未改源码）：无任何开源义务，宽松程度等同 MIT / Apache 场景。
- **改过源文件**并分发：把你改动的那些文件以 MPL 2.0 公开源码即可（其余代码仍可闭源）。

### 致谢（可选，不强制）

MPL 2.0 不要求致谢。愿意的话在 README 或"关于"界面加一行就行：

> Powered by **gdx-backend** (MPL-2.0) — https://github.com/authorZhao/gdx-backend

改过源码的话再加一句"(modified)"。

## 2. 不在 MPL 之内的部分

### 2.1 从 libGDX 拷进来的源码（Apache 2.0）

`sdl3` 模块的 `com.badlogic.gdx.backends.lwjgl3.*` 包里有 26 个文件是从 libGDX 1.14.2 的 `gdx-backend-lwjgl3` **源码级拷贝**来的
（GL20–32 转发、Files / Net / Preferences、OpenAL 音频栈）。它们是 **libGDX 的代码，Apache License 2.0**，版权头原样保留，
文件第一行标着 `[COPIED VERBATIM]`。其中 4 个有改动，改动处都写了 `[SDL3 CHANGE]`。

- 如果你改了这些文件并分发：按 **Apache 2.0** 的条款来（保留版权头和许可证、写明改过），不是 MPL。
- 明细（哪 26 个、哪 4 个改了什么、哪几个上游本来就没有版权头）见根目录的 [NOTICE](../NOTICE)。

### 2.2 运行时依赖

你的应用分发时会带上这些，各自的许可证不变：

| 依赖 | 许可证 | 用途 |
|------|--------|------|
| [libGDX](https://libgdx.com)（gdx、gdx-platform 的 natives） | Apache 2.0 | 底层引擎；这个后端接在它上面 |
| [LWJGL](https://www.lwjgl.org) 3.4.x（lwjgl、lwjgl-sdl、lwjgl-opengl、lwjgl-openal、lwjgl-stb 及 natives） | BSD 3-Clause | SDL3 和 OpenGL 的绑定 |
| [SDL](https://www.libsdl.org/) 3.4.x（在 lwjgl-sdl 的 natives 里） | zlib License | 窗口、事件、输入法、音频、文件对话框 |
| [OpenAL Soft](https://openal-soft.org/)（在 lwjgl-openal 的 natives 里） | LGPL-2.0-or-later | 缺省音频那条路的混音器；不想带就切到 `AudioApi.SDL` |
| [stb](https://github.com/nothings/stb)（在 lwjgl-stb 的 natives 里） | Public Domain / MIT-0 | ogg 解码等 |
| [JLayer](https://github.com/libgdx/libgdx) 1.0.1-gdx | LGPL 2.1 | mp3 解码 |
| [JOrbis](https://www.jcraft.com/jorbis/) 0.0.17 | LGPL 2.1 | OpenAL 那条路的 ogg 解码 |

> 官方 `gdx-backend-lwjgl3` 带的也是同一批依赖，合规上没有新增的东西。Apache 2.0 的库（libGDX）分发时要附上它的 LICENSE 和 NOTICE；
> LGPL 的 jar（JLayer、JOrbis）和动态库（OpenAL Soft）是未改动地以"可替换的依赖"形式使用的，满足 LGPL 的要求。

### 2.3 只有本仓库的开发 / 构建用到（使用者的应用里没有）

| 依赖 | 许可证 | 用途 |
|------|--------|------|
| Gradle | Apache 2.0 | 构建 |

## 3. LICENSE / NOTICE 文件

- `LICENSE`：MPL 2.0 全文。
- `NOTICE`：归属声明 + 拷贝进源码的第三方代码明细 + 依赖一览。
- 分发你自己的应用时：保留本仓库的 LICENSE / NOTICE；若修改过本项目的源文件并分发，按 MPL 2.0 公开这些文件的源码，并按需附上所依赖库的许可。

## 4. 反过来：贡献回 gdx-backend

提 PR 即视为你同意以 MPL 2.0 许可贡献代码（与项目一致）。从别的项目拷代码进来的时候，保留它的版权头和许可证标注，
并在 `NOTICE` 里加一条。重大改动请在 PR 里说明。
