<p align="center">
  <img src="assets/icon_condensed.png" width="256" height="256" alt="Project Icon">
</p>

<h1 align="center">Windows in Minecraft</h1>

<p align="center">
  <b>Interact with your Windows desktop, directly inside of your Minecraft world. No limits.</b>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/License-GPLv3-blue.svg" alt="License: GPL v3">
  <img src="https://img.shields.io/badge/Minecraft-1.20.1-green.svg" alt="Minecraft Version">
  <img src="https://img.shields.io/badge/Platform-Windows-0078D4.svg" alt="Platform: Windows">
</p>

---

## § Overview

**Windows in Minecraft** is an experimental mod that brings your actual desktop operating system straight into the Minecraft rendering pipeline. Instead of 2D overlays or blocks with displays, this project lets you spawn, move, resize, and interact with real desktop windows directly inside the 3D world.

**_HEAVILY_** inspired by [waylandcraft](https://github.com/EVV1E/waylandcraft) and [Bog's video](https://www.youtube.com/watch?v=_JyqwPXNeG4&) on that mod, this project instead targets the Windows ecosystem using native graphics capture (WGC) and DXGI pipelines via a C++ bridge.

<img alt="image" src="assets/showcase_screenshot.png" />

---

## ◈ Features

- **Interactive 3D Panels:** Spawn desktop window panels anywhere in your world.
- **Direct Mouse Input:** Click, drag, and resize floating windows directly in-game.
- **Native Window Pipeline:** Built around low-latency native window capture rather than slow, pixel-by-pixel screen grabbing.
- **Targets Fabric and Forge on Minecraft 1.20.1:** Java 17 compatible backport of the current Wincraft feature set.

---

## ▽ Setup & Download

Build either loader variant from its own directory. The Forge build uses Forge 47.4.20 and LWJGL 3.3.1; install only the jar matching your loader.

It is V to open the window spawning menu, and X to close a menu that you have open. There are also gazillion other quirks regarding how windows and input focus, and i consider that quite broken, so consider the current versions and this repo overall as a crappy "proof of concept" made in two evenings with opencode, to say the least.

---

## ◇ Roadmap

- [x] Basic 3D panel rendering & test canvas
- [x] Mouse raycasting, window dragging, and resizing
- [x] **Native App Capture:** Streaming live Windows apps (Notepad, browser, Spotify) via JNA, C++ and WGC
- [ ] Window management (border dragging, rotation, global UI)
- [ ] Modrinth / CurseForge releases

---

## ⬡ Building & Setup

### Prerequisites

- **JDK 17** (Gradle and your IDE must point to `JAVA_HOME` set to JDK 17)
- `MSVC` and `CMake` (for native C++ bridge compilation)

### Building & Running

1. Clone the repository:

   ```bash
   git clone [https://github.com/Chikamiri/windows-in-minecraft](https://github.com/Chikamiri/windows-in-minecraft)
   ```

2. Build Fabric with `gradlew.bat build` from this directory. Build or run Forge from `forge/` with `gradlew.bat build` or `gradlew.bat runClient`.

### Toolchain Stack

| Component     | Version               | Configuration Location                     |
| ------------- | --------------------- | ------------------------------------------ |
| Minecraft     | 1.20.1                | `gradle.properties` (`minecraft_version`)  |
| Fabric Loader | 0.16.14               | `gradle.properties` (`loader_version`)     |
| Fabric API    | 0.92.12+1.20.1        | `gradle.properties` (`fabric_api_version`) |
| Fabric Loom   | 1.18.4                | `gradle.properties` (`loom_version`)       |
| Forge         | 47.4.20               | `forge/gradle.properties` (`forge_version`) |
| LWJGL         | 3.3.1                 | `forge/gradle.properties` (`lwjgl_version`) |
| Java          | 17                    | `build.gradle` (`release = 17`)            |

---

## ¶ License

Read `LICENSE` (GPLv3)
