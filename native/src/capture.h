#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>

#include <windows.h>

// Capture core. Knows nothing about Minecraft, Java or any renderer.
	// Pipeline: WGC frame pool -> GPU copy to staging texture -> Map -> RGBA8 CPU buffer.
	// Everything here is single-threaded: call from the shared Java capture worker.
namespace wc {

// Creates the shared D3D11 device and the WinRT apartment. Idempotent.
bool Initialize();

// Drops the shared device. Close all sessions first.
void Shutdown();

class CaptureSession {
public:
	explicit CaptureSession(HWND target);
	~CaptureSession();

	CaptureSession(const CaptureSession &) = delete;
	CaptureSession &operator=(const CaptureSession &) = delete;

	// Creates the GraphicsCaptureItem, frame pool and session, then starts capture.
	bool Start(bool gpuInterop = false);

	// GPU interop: shared texture ring and keyed-mutex handoff to GL.
	void *GpuSharedHandle(uint32_t index) const;
	int32_t RefreshGpuTexture();
	uint32_t GpuWidth() const;
	uint32_t GpuHeight() const;
	static constexpr uint32_t GpuBufferCount() { return 3; }

	// Drains the frame pool, keeps the newest frame and copies it to the CPU.
	// Returns true when the CPU buffer has been refreshed with a new frame.
	// The CPU copy is one frame behind the GPU copy, so it never stalls on Map.
	bool Poll();

	uint32_t Width() const;
	uint32_t Height() const;
	void DebugStats(uint64_t &framePoolFrames, uint64_t &mappedFrames, uint64_t &mapFailures) const;

	// Box-filters the last frame down to dstWidth x dstHeight and writes RGBA8
	// (bytes R,G,B,A per pixel) into dst. Returns bytes written, or 0 if there is
	// no frame or capacity is too small. Works for any size, including upscaling.
	size_t CopyRgbaScaled(uint8_t *dst, size_t capacity, uint32_t dstWidth, uint32_t dstHeight) const;

	HWND Window() const;

private:
	struct Impl;
	std::unique_ptr<Impl> m_impl;
};

}  // namespace wc
