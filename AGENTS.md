# Repository Guidelines

## Project Overview

LiquidBounce CEF is a GPL-3.0 add-on for [LiquidBounce](https://github.com/CCBlueX/LiquidBounce) (Fabric, Minecraft 26.4.1).
It offers Chromium as a browser backend through a modified [JCEF](https://github.com/CCBlueX/java-cef) (`java-cef/`
submodule). The client integration is Kotlin (`src/main/kotlin`), the off-screen runtime, downloader, and GPU frame
importers are legacy Java (`src/main/java`), and `:jcef` is a resident Java-only nested jar. The client's rules in its
[AGENTS.md](https://github.com/CCBlueX/LiquidBounce/blob/main/AGENTS.md) hold here too; this file only adds what
differs.

## Architecture & Data Flow

```mermaid
flowchart LR
    LB["LiquidBounce BrowserBackendManager"] -->|"update() every frame"| BE["CefBrowserBackend"]
    BE -->|"initialize / release / terminate"| RT["CefRuntime"]
    BE --> BR["CefBackedBrowser"]
    BR --> OB["CefOffscreenBrowser"]
    OB -->|"onPaint / onAcceleratedPaint"| TR["CefTextureRenderer"]
    TR -->|"GPU import (dmabuf, D3D11, IOSurface)"| AP["AcceleratedPaintBackend"]
    TR -->|"BrowserTexture"| LB
```

- `:jcef` compiles the `java-cef` submodule and `ShutdownSignals`, is nested in the add-on jar, and is marked
  `ModLoader-Resident`: it stays loaded when ModLoader unloads the add-on, so it is Java-only and references nothing
  from Minecraft or Kotlin. `release()` closes browsers and leaves Chromium running; the next `start()` attaches to it.
- `terminate()` closes every browser before Chromium shuts down; the other way round it crashes in their close callback.
  On macOS `N_DoMessageLoopWork()` only queues its work, which runs once SDL pumps events.
- Neither Chromium nor JCEF natives are in the jar. `CefNativesManager` downloads them from `api.liquidbounce.net`
  (falling back to `api.ccbluex.net` and `nossl.api.liquidbounce.net`) into `LiquidBounce/mcef/libraries` or
  `LB_BROWSER_LIBRARIES`, using the client's `OkHttpClient` and multi-part range downloads.
- `AcceleratedPaint` (`Auto`/`On`/`Off`, F12 outside a world, `LB_BROWSER_DISABLE_ACCELERATION=true`) controls GPU frame
  import. On X11, `MixinRenderSystem` requests EGL when `CefAccelerationSupport.isX11AcceleratedPaintPossible()` holds.

## Key Directories

| Path | What |
|---|---|
| `src/main/kotlin/.../cef/backend` | `CefBrowserBackend`, `AcceleratedPaint` |
| `src/main/kotlin/.../cef/browser`, `src/main/java/.../cef/browser` | `CefBackedBrowser`, `CefOffscreenBrowser`, `CefClientWrapper`, drag, cursor, keyboard fallback |
| `src/main/java/.../cef/frame` | `CefTextureRenderer`, `AcceleratedPaintBackend` and platform importers, `CefAccelerationSupport`, `EglUtils` |
| `src/main/java/.../cef/runtime` | `CefRuntime`, `CefRuntimeSettings`, `CefPlatform`, `CefHelper`, `ChromiumLog` |
| `src/main/java/.../cef/download`, `src/main/kotlin/.../cef/download` | `CefNativesManager`, `FileUtils`, `MultiPartDownloader`, `HashValidator`, progress forwarder |
| `src/main/kotlin/.../cef/error` | `CefQuickFixes`, `JcefIsntCompatible` |
| `src/main/java/.../cef/mixin` | `MixinRenderSystem` |
| `jcef/` | Resident `:jcef` Gradle subproject (`java-cef` sources and `ShutdownSignals`) |
| `src/test`, `src/gametest` | JUnit unit tests and Fabric client game tests (`CefGameTest`, `FileDropGameTest`, `ShutdownGameTest`) |

## Development Commands

```bash
./gradlew build                  # Java, Kotlin, unit tests, detekt, ABI check
./gradlew updateKotlinAbi        # after a deliberate change of the public API, commit api/
./gradlew test                   # unit tests only

# in game, headless on Linux
SDL_VIDEO_FORCE_EGL=1 xvfb-run -a -s "-screen 0 1920x1080x24" ./gradlew runClientGameTest
```

- `-Pgametest.libraries=<dir>` keeps downloaded JCEF natives between runs; the run directory is wiped every time.

## Code Conventions

- Stay inside the ask and write the least code that fully solves it. Search before adding a helper.
- No comments in new code, in Kotlin, Java, and workflows alike. A comment the change moves or edits stays.
- Kotlin: explicit API mode, everything but `CefAddon` is `internal`. detekt runs with the client's config and fails the
  build; fix the code instead of suppressing.
- Legacy Java stays Java unless asked; new non-mixin code goes in Kotlin. JSpecify `@NullMarked` / `@Nullable` on Java.
- A value of the game or of a library comes from there, not from a constant of our own.
- Game tests and CI jobs get a timeout; anything that starts a JVM gets a heap limit.

## Commits, Pull Requests and Issues

As in LiquidBounce: `type(scope): subject`, lowercase, 2 to 6 words, no body unless the subject leaves the reader
guessing. Scopes here are a system (`linux`, `windows`, `macos`), `jcef`, `ci`, or none. One concern per pull request,
never a fix or a feature inside a refactor. A pull request in which an agent wrote code ends with
`Agent: <tool> (<model>)`. No `Co-Authored-By` for an AI tool, and code and docs never mention AI.
