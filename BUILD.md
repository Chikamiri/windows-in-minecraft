# WindowsCraft: build and run guide

Targets: Minecraft 1.20.1 on Fabric Loader 0.16.14 / Fabric API 0.92.12+1.20.1, or Forge 47.4.20 with LWJGL 3.3.1. Both builds use Java 17 and Windows x64.

Wincraft captures desktop windows with Windows Graphics Capture and D3D11. Java 17 calls the native DLL and Win32 APIs through JNA; the JNA dependency is bundled in the mod jar. The experimental GPU transfer mode imports a three-texture D3D11 ring into OpenGL and falls back to CPU capture if interop fails.

## Requirements

- JDK 17
- CMake 3.21 or newer
- Visual Studio C++ x64 build tools and a Windows 10/11 SDK

## Build and run

```bat
gradlew.bat build
gradlew.bat runClient
```

For Forge, run these from the `forge/` directory using its Gradle 8.8 wrapper:

```bat
gradlew.bat build
gradlew.bat runClient
```

Gradle builds `native/windowscraft_native.dll`, copies it into client resources, compiles the Java mod for Java 17, and packages the native DLL and JNA as nested/runtime dependencies. The project uses official Mojang mappings for Minecraft 1.20.1.

Both builds compile the shared native DLL with CMake's Visual Studio 18 2026 generator. If that generator is not installed, change the generator in the corresponding `build.gradle` to the Visual Studio version installed on the machine.

## Capture modes

In the launcher, **New windows: CPU transfer / GPU interop** selects the path for subsequently opened windows. CPU transfer is the default. GPU interop requires `GL_EXT_memory_object_win32` and `GL_EXT_win32_keyed_mutex`; it keeps showing the last completed frame while D3D11 writes another ring slot. It may fall back to CPU capture on unsupported adapters, failed imports, capture-size changes, or synchronization errors.

Windows Graphics Capture may behave inconsistently with true exclusive fullscreen applications. Windowed and borderless modes work through the desktop compositor and are the recommended choice for those applications.

## Native pipeline

```text
Windows window -> Windows Graphics Capture -> D3D11
  CPU mode: staging texture -> mapped RGBA frame -> JNA -> OpenGL texture upload
  GPU mode: shared D3D11 texture ring -> keyed mutex -> imported OpenGL texture
```

The native C++ ABI in `native/src/exports.cpp` must stay in sync with the JNA bindings in `NativeCapture.java`. Calls sharing the D3D11 immediate context are serialized by `NativeCaptureWorker`.
