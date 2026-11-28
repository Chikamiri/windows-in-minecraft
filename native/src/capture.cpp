#include "capture.h"

#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Graphics.Capture.h>
#include <winrt/Windows.Graphics.DirectX.Direct3D11.h>
#include <winrt/Windows.Graphics.DirectX.h>
#include <winrt/Windows.Graphics.h>

#include <windows.graphics.capture.interop.h>

#include <d3d11.h>
#include <dxgi.h>
#include <dxgi1_2.h>

#include <algorithm>
#include <array>
#include <cstring>
#include <vector>

// Exported by d3d11.dll. Wraps a DXGI device as a WinRT IDirect3DDevice.
extern "C" HRESULT __stdcall
CreateDirect3D11DeviceFromDXGIDevice(IDXGIDevice *dxgiDevice,
                                     ::IInspectable **graphicsDevice);

// Not declared by the SDK's interop headers in every version, so declared here.
// Gets the underlying DXGI interface from a WinRT Direct3D surface.
MIDL_INTERFACE("A9B3D012-3DF2-4EE3-B8D1-8695F457D3C1")
IDirect3DDxgiInterfaceAccess : public IUnknown {
  virtual HRESULT STDMETHODCALLTYPE GetInterface(REFIID iid, void **object) = 0;
};

namespace wc {
namespace {

namespace capture = winrt::Windows::Graphics::Capture;
namespace directx = winrt::Windows::Graphics::DirectX;
namespace directx11 = winrt::Windows::Graphics::DirectX::Direct3D11;

constexpr auto kPixelFormat =
    directx::DirectXPixelFormat::B8G8R8A8UIntNormalized;
constexpr int kBufferCount = 2;

struct SharedDevice {
  winrt::com_ptr<ID3D11Device> d3d;
  winrt::com_ptr<ID3D11DeviceContext> context;
  directx11::IDirect3DDevice winrtDevice{nullptr};
};

SharedDevice g_device;
bool g_initialized = false;

// Pulls the DXGI interface (here ID3D11Texture2D) out of a WinRT surface.
template <typename T>
winrt::com_ptr<T>
GetDxgiInterface(winrt::Windows::Foundation::IInspectable const &object) {
  auto access = object.as<IDirect3DDxgiInterfaceAccess>();
  winrt::com_ptr<T> result;
  winrt::check_hresult(
      access->GetInterface(winrt::guid_of<T>(), result.put_void()));
  return result;
}

} // namespace

// ---------------------------------------------------------------------------
// Shared device
// ---------------------------------------------------------------------------

bool Initialize() {
  if (g_initialized) {
    return true;
  }

  try {
    // MTA is what the frame pool needs. S_FALSE (already MTA) is not an
    // exception.
    winrt::init_apartment(winrt::apartment_type::multi_threaded);
  } catch (winrt::hresult_error const &) {
    // Thread already has a different apartment model. Continue and hope it is
    // usable.
  }

  // BGRA support is required so D3D surfaces can be wrapped for WinRT.
  const D3D_FEATURE_LEVEL levels[] = {D3D_FEATURE_LEVEL_11_1,
                                      D3D_FEATURE_LEVEL_11_0};
  winrt::com_ptr<ID3D11Device> device;
  winrt::com_ptr<ID3D11DeviceContext> context;
  HRESULT hr = D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr,
                                 D3D11_CREATE_DEVICE_BGRA_SUPPORT, levels,
                                 ARRAYSIZE(levels), D3D11_SDK_VERSION,
                                 device.put(), nullptr, context.put());
  if (FAILED(hr)) {
    return false;
  }

  auto dxgiDevice = device.as<IDXGIDevice>();
  ::IInspectable *raw = nullptr;
  hr = CreateDirect3D11DeviceFromDXGIDevice(dxgiDevice.get(), &raw);
  if (FAILED(hr)) {
    return false;
  }

  auto inspectable = winrt::Windows::Foundation::IInspectable{
      raw, winrt::take_ownership_from_abi};

  g_device.d3d = device;
  g_device.context = context;
  g_device.winrtDevice = inspectable.as<directx11::IDirect3DDevice>();
  g_initialized = true;
  return true;
}

void Shutdown() {
  g_device = SharedDevice{};
  g_initialized = false;
}

// ---------------------------------------------------------------------------
// Session
// ---------------------------------------------------------------------------

struct CaptureSession::Impl {
  HWND hwnd = nullptr;
  capture::GraphicsCaptureItem item{nullptr};
  capture::Direct3D11CaptureFramePool pool{nullptr};
  capture::GraphicsCaptureSession session{nullptr};

  // D3D11 texture ring imported by OpenGL through EXT_memory_object_win32.
  struct GpuSlot {
    winrt::com_ptr<ID3D11Texture2D> texture;
    winrt::com_ptr<IDXGIKeyedMutex> mutex;
    HANDLE sharedHandle = nullptr;
  };
  std::array<GpuSlot, 3> gpuSlots;
  uint32_t nextGpuSlot = 0;
  uint32_t gpuWidth = 0;
  uint32_t gpuHeight = 0;

  // Two staging textures: copy into one while the other is mapped by the CPU.
  winrt::com_ptr<ID3D11Texture2D> staging[2];
  int writeIndex = 0;
  int readIndex = 0;
  bool hasPending =
      false; // staging[readIndex] holds a copied frame not mapped yet

  uint32_t width = 0;
  uint32_t height = 0;
  std::vector<uint8_t> rgba; // CPU copy, RGBA8
	uint64_t framePoolFrames = 0;
	uint64_t mappedFrames = 0;
	uint64_t mapFailures = 0;

  // (Re)creates staging textures and the CPU buffer for a new frame size.
  void ResetStaging(uint32_t newWidth, uint32_t newHeight) {
    width = newWidth;
    height = newHeight;
    hasPending = false;
    writeIndex = 0;
    readIndex = 0;

    D3D11_TEXTURE2D_DESC desc{};
    desc.Width = newWidth;
    desc.Height = newHeight;
    desc.MipLevels = 1;
    desc.ArraySize = 1;
    desc.Format = DXGI_FORMAT_B8G8R8A8_UNORM; // matches kPixelFormat
    desc.SampleDesc.Count = 1;
    desc.Usage = D3D11_USAGE_STAGING;
    desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;

    for (auto &texture : staging) {
      winrt::check_hresult(
          g_device.d3d->CreateTexture2D(&desc, nullptr, texture.put()));
    }

    rgba.assign(static_cast<size_t>(newWidth) * newHeight * 4, 0);
  }
};

CaptureSession::CaptureSession(HWND target) : m_impl(std::make_unique<Impl>()) {
  m_impl->hwnd = target;
}

CaptureSession::~CaptureSession() {
  if (!m_impl) {
    return;
  }
  if (m_impl->session) {
    m_impl->session.Close();
  }
  if (m_impl->pool) {
    m_impl->pool.Close();
  }
  for (auto &slot : m_impl->gpuSlots) {
    if (slot.sharedHandle) {
      CloseHandle(slot.sharedHandle);
      slot.sharedHandle = nullptr;
    }
  }
}

bool CaptureSession::Start(bool gpuInterop) {
  if (!g_initialized || !m_impl->hwnd) {
    return false;
  }

  try {
    auto interop = winrt::get_activation_factory<capture::GraphicsCaptureItem,
                                                 IGraphicsCaptureItemInterop>();

    capture::GraphicsCaptureItem item{nullptr};
    winrt::check_hresult(interop->CreateForWindow(
        m_impl->hwnd,
        winrt::guid_of<ABI::Windows::Graphics::Capture::IGraphicsCaptureItem>(),
        reinterpret_cast<void **>(winrt::put_abi(item))));
    m_impl->item = item;

    const auto size = item.Size();
    if (size.Width <= 0 || size.Height <= 0) {
      return false; // minimized or not yet laid out
    }

	if (gpuInterop) {
	// A ring lets GL keep sampling the last completed frame while D3D11 copies
	// the next frame into a different free slot.
    D3D11_TEXTURE2D_DESC sharedDesc{};
    sharedDesc.Width = static_cast<UINT>(size.Width);
    sharedDesc.Height = static_cast<UINT>(size.Height);
    sharedDesc.MipLevels = 1;
    sharedDesc.ArraySize = 1;
    sharedDesc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
    sharedDesc.SampleDesc.Count = 1;
    sharedDesc.Usage = D3D11_USAGE_DEFAULT;
    sharedDesc.BindFlags = D3D11_BIND_SHADER_RESOURCE;
    sharedDesc.MiscFlags = D3D11_RESOURCE_MISC_SHARED_NTHANDLE |
                           D3D11_RESOURCE_MISC_SHARED_KEYEDMUTEX;
    m_impl->gpuWidth = sharedDesc.Width;
    m_impl->gpuHeight = sharedDesc.Height;
	for (auto &slot : m_impl->gpuSlots) {
	  winrt::check_hresult(g_device.d3d->CreateTexture2D(
	      &sharedDesc, nullptr, slot.texture.put()));
	  slot.mutex = slot.texture.as<IDXGIKeyedMutex>();
	  auto sharedResource = slot.texture.as<IDXGIResource1>();
	  winrt::check_hresult(sharedResource->CreateSharedHandle(
	      nullptr, DXGI_SHARED_RESOURCE_READ | DXGI_SHARED_RESOURCE_WRITE,
	      nullptr, &slot.sharedHandle));
	  std::vector<uint8_t> initial(static_cast<size_t>(sharedDesc.Width) * sharedDesc.Height * 4, 0);
	  for (size_t i = 3; i < initial.size(); i += 4) initial[i] = 255;
	  g_device.context->UpdateSubresource(slot.texture.get(), 0, nullptr,
	      initial.data(), sharedDesc.Width * 4, 0);
	}
	}

    // Free-threaded pool: we poll it ourselves, so no DispatcherQueue is
    // needed.
    m_impl->pool = capture::Direct3D11CaptureFramePool::CreateFreeThreaded(
        g_device.winrtDevice, kPixelFormat, kBufferCount, size);
    m_impl->session = m_impl->pool.CreateCaptureSession(item);

    // Both calls can throw on older Windows builds. Failing them is not fatal.
    try {
      m_impl->session.IsBorderRequired(false);
    } catch (...) {
    }
    try {
      // The cursor is drawn later by Minecraft, not baked into the frame.
      m_impl->session.IsCursorCaptureEnabled(false);
    } catch (...) {
    }

    m_impl->session.StartCapture();
    return true;
  } catch (winrt::hresult_error const &) {
    return false;
  }
}

void *CaptureSession::GpuSharedHandle(uint32_t index) const {
	return index < m_impl->gpuSlots.size() ? m_impl->gpuSlots[index].sharedHandle : nullptr;
}

uint32_t CaptureSession::GpuWidth() const { return m_impl->gpuWidth; }

uint32_t CaptureSession::GpuHeight() const { return m_impl->gpuHeight; }

int32_t CaptureSession::RefreshGpuTexture() {
  auto &m = *m_impl;
  if (!m.pool || !m.gpuSlots[0].texture) {
    return -2;
  }

  capture::Direct3D11CaptureFrame latest{nullptr};
	bool acquired = false;
	int32_t selected = -1;
	try {
    for (;;) {
      auto next = m.pool.TryGetNextFrame();
      if (!next) break;
      if (latest) latest.Close();
      latest = next;
    }

    if (!latest) return -1;

    // Key 0 is D3D ownership; key 1 is GL ownership. Try each ring slot
    // without waiting, since GL may still be displaying one of them.
    for (uint32_t offset = 0; offset < m.gpuSlots.size(); ++offset) {
      const uint32_t index = (m.nextGpuSlot + offset) % static_cast<uint32_t>(m.gpuSlots.size());
      if (m.gpuSlots[index].mutex->AcquireSync(0, 0) == S_OK) {
        selected = static_cast<int32_t>(index);
        m.nextGpuSlot = (index + 1) % static_cast<uint32_t>(m.gpuSlots.size());
        break;
      }
    }
    if (selected < 0) {
      latest.Close();
      return -1;
    }
	acquired = true;

    if (latest) {
      const auto content = latest.ContentSize();
      if (content.Width != static_cast<int32_t>(m.gpuWidth) ||
          content.Height != static_cast<int32_t>(m.gpuHeight)) {
        latest.Close();
        m.gpuSlots[selected].mutex->ReleaseSync(0);
        acquired = false;
        return -2; // Java falls back rather than sampling a stale-sized import.
      }
      auto surface = latest.Surface();
      auto texture = GetDxgiInterface<ID3D11Texture2D>(surface);
      const UINT copyWidth = static_cast<UINT>(std::min<int32_t>(content.Width, m.gpuWidth));
      const UINT copyHeight = static_cast<UINT>(std::min<int32_t>(content.Height, m.gpuHeight));
      if (copyWidth > 0 && copyHeight > 0) {
        const D3D11_BOX box{0, 0, 0, copyWidth, copyHeight, 1};
        g_device.context->CopySubresourceRegion(m.gpuSlots[selected].texture.get(), 0, 0, 0, 0,
                                                texture.get(), 0, &box);
      }
      latest.Close();
    }

    // Submit the D3D writes before releasing ownership to the GL server.
    g_device.context->Flush();
    const HRESULT releaseHr = m.gpuSlots[selected].mutex->ReleaseSync(1);
	acquired = false;
    return SUCCEEDED(releaseHr) ? selected : -2;
  } catch (winrt::hresult_error const &) {
    if (latest) latest.Close();
    // Avoid leaving the shared resource owned by D3D after an error.
	if (acquired && selected >= 0) m.gpuSlots[selected].mutex->ReleaseSync(0);
    return -2;
  }
}

bool CaptureSession::Poll() {
  auto &m = *m_impl;
  if (!m.pool) {
    return false;
  }

  // Maps the staging texture that holds the previous frame and converts it to
  // RGBA. Also used when no new frame arrived: a window that does not repaint
  // would otherwise keep its one copied frame pending forever and never appear.
  auto mapPending = [&m]() -> bool {
    if (!m.hasPending) {
      return false;
    }
    m.hasPending = false;

    ID3D11Resource *resource = m.staging[m.readIndex].get();
    D3D11_MAPPED_SUBRESOURCE mapped{};
    if (FAILED(
            g_device.context->Map(resource, 0, D3D11_MAP_READ, 0, &mapped))) {
		++m.mapFailures;
      return false;
    }

    const auto *src = static_cast<const uint8_t *>(mapped.pData);
    const size_t rowBytes = static_cast<size_t>(m.width) * 4;

    for (size_t y = 0; y < m.height; ++y) {
      const uint8_t *srcRow = src + y * mapped.RowPitch;
      uint8_t *dstRow = m.rgba.data() + y * rowBytes;
      // BGRA -> RGBA, opaque alpha.
      for (size_t x = 0; x < rowBytes; x += 4) {
        dstRow[x + 0] = srcRow[x + 2];
        dstRow[x + 1] = srcRow[x + 1];
        dstRow[x + 2] = srcRow[x + 0];
        dstRow[x + 3] = 255;
      }
    }

    g_device.context->Unmap(resource, 0);
	++m.mappedFrames;
    return true;
  };

  try {
    // Drain the pool and keep only the newest frame so the view never lags
    // behind.
    capture::Direct3D11CaptureFrame latest{nullptr};
    for (;;) {
      auto next = m.pool.TryGetNextFrame();
      if (!next) {
        break;
      }
      if (latest) {
        latest.Close();
      }
      latest = next;
    }
    if (!latest) {
      return mapPending();
    }
	++m.framePoolFrames;

    const auto content = latest.ContentSize();
    if (content.Width <= 0 || content.Height <= 0) {
      latest.Close();
      return false;
    }

    const auto newWidth = static_cast<uint32_t>(content.Width);
    const auto newHeight = static_cast<uint32_t>(content.Height);
    if (newWidth != m.width || newHeight != m.height) {
      m.pool.Recreate(g_device.winrtDevice, kPixelFormat, kBufferCount,
                      content);
      m.ResetStaging(newWidth, newHeight);
    }

    // GPU side: copy the frame into the staging texture for this frame.
    auto surface = latest.Surface();
    auto texture = GetDxgiInterface<ID3D11Texture2D>(surface);
    const D3D11_BOX box{0, 0, 0, m.width, m.height, 1};
    g_device.context->CopySubresourceRegion(m.staging[m.writeIndex].get(), 0, 0,
                                            0, 0, texture.get(), 0, &box);
    latest.Close();

    // CPU side: map the staging texture copied on the previous call.
    bool produced = mapPending();

    m.readIndex = m.writeIndex;
    m.writeIndex ^= 1;
    m.hasPending = true;
    return produced;
  } catch (winrt::hresult_error const &) {
    return false;
  }
}

uint32_t CaptureSession::Width() const { return m_impl->width; }

uint32_t CaptureSession::Height() const { return m_impl->height; }

void CaptureSession::DebugStats(uint64_t &framePoolFrames, uint64_t &mappedFrames,
                                uint64_t &mapFailures) const {
	framePoolFrames = m_impl->framePoolFrames;
	mappedFrames = m_impl->mappedFrames;
	mapFailures = m_impl->mapFailures;
}

size_t CaptureSession::CopyRgbaScaled(uint8_t *dst, size_t capacity,
                                      uint32_t dstWidth,
                                      uint32_t dstHeight) const {
  const auto &m = *m_impl;
  if (!dst || m.rgba.empty() || m.width == 0 || m.height == 0 ||
      dstWidth == 0 || dstHeight == 0) {
    return 0;
  }

  const size_t bytes = static_cast<size_t>(dstWidth) * dstHeight * 4;
  if (capacity < bytes) {
    return 0;
  }

  // Fast path if no scaling is needed
  if (m.width == dstWidth && m.height == dstHeight) {
    std::memcpy(dst, m.rgba.data(), bytes);
    return bytes;
  }

  // Each destination pixel averages the block of source pixels it covers.
  // Blocks are at least one source pixel wide, so upscaling still samples
  // something.
  for (uint32_t dy = 0; dy < dstHeight; ++dy) {
    uint32_t sy0 =
        static_cast<uint32_t>(static_cast<uint64_t>(dy) * m.height / dstHeight);
    uint32_t sy1 = static_cast<uint32_t>(static_cast<uint64_t>(dy + 1) *
                                         m.height / dstHeight);
    if (sy1 <= sy0) {
      sy1 = sy0 + 1;
    }

    for (uint32_t dx = 0; dx < dstWidth; ++dx) {
      uint32_t sx0 =
          static_cast<uint32_t>(static_cast<uint64_t>(dx) * m.width / dstWidth);
      uint32_t sx1 = static_cast<uint32_t>(static_cast<uint64_t>(dx + 1) *
                                           m.width / dstWidth);
      if (sx1 <= sx0) {
        sx1 = sx0 + 1;
      }

      uint64_t sum[4] = {0, 0, 0, 0};
      uint64_t count = 0;
      for (uint32_t sy = sy0; sy < sy1; ++sy) {
        const uint8_t *row =
            m.rgba.data() + static_cast<size_t>(sy) * m.width * 4;
        for (uint32_t sx = sx0; sx < sx1; ++sx) {
          const uint8_t *px = row + static_cast<size_t>(sx) * 4;
          sum[0] += px[0];
          sum[1] += px[1];
          sum[2] += px[2];
          sum[3] += px[3];
          ++count;
        }
      }

      uint8_t *out = dst + (static_cast<size_t>(dy) * dstWidth + dx) * 4;
      for (int channel = 0; channel < 4; ++channel) {
        out[channel] = static_cast<uint8_t>(sum[channel] / count);
      }
    }
  }

  return bytes;
}

HWND CaptureSession::Window() const { return m_impl->hwnd; }

} // namespace wc
