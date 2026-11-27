use std::env;
use std::fs::File;
use std::io::Write;
use std::sync::mpsc;
use std::time::{Duration, Instant};

use windows::core::{Interface, Result as WinResult, HSTRING};
use windows::Graphics::Capture::{Direct3D11CaptureFrame, Direct3D11CaptureFramePool, GraphicsCaptureItem};
use windows::Graphics::DirectX::Direct3D11::IDirect3DDevice;
use windows::Graphics::DirectX::DirectXPixelFormat;
use windows::Graphics::SizeInt32;
use windows::Win32::Foundation::{HMODULE, HWND};
use windows::Win32::Graphics::Direct3D::D3D_DRIVER_TYPE_HARDWARE;
use windows::Win32::Graphics::Direct3D11::{
    D3D11CreateDevice, ID3D11Device, ID3D11DeviceContext, ID3D11Texture2D, D3D11_CPU_ACCESS_READ,
    D3D11_CREATE_DEVICE_BGRA_SUPPORT, D3D11_MAP_READ, D3D11_MAPPED_SUBRESOURCE, D3D11_SDK_VERSION,
    D3D11_TEXTURE2D_DESC, D3D11_USAGE_STAGING,
};
use windows::Win32::Graphics::Dxgi::IDXGIDevice;
use windows::Win32::System::WinRT::Direct3D11::{
    CreateDirect3D11DeviceFromDXGIDevice, IDirect3DDxgiInterfaceAccess,
};
use windows::Win32::System::WinRT::Graphics::Capture::IGraphicsCaptureItemInterop;
use windows::Win32::System::WinRT::{RoGetActivationFactory, RoInitialize, RO_INIT_MULTITHREADED};

struct Options {
    hwnd: isize,
    width: usize,
    height: usize,
    frames: usize,
    out: Option<String>,
}

fn parse_args() -> std::result::Result<Options, String> {
    let mut hwnd = 0isize;
    let mut width = 0usize;
    let mut height = 0usize;
    let mut frames = 1usize;
    let mut out = None;
    let mut args = env::args().skip(1);
    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--hwnd" => {
                let value = args.next().ok_or("--hwnd 缺少值")?;
                hwnd = parse_hwnd(&value)?;
            }
            "--width" => width = args.next().ok_or("--width 缺少值")?.parse().map_err(|_| "width 无效")?,
            "--height" => height = args.next().ok_or("--height 缺少值")?.parse().map_err(|_| "height 无效")?,
            "--frames" => frames = args.next().ok_or("--frames 缺少值")?.parse().map_err(|_| "frames 无效")?,
            "--out" => out = Some(args.next().ok_or("--out 缺少值")?),
            "-h" | "--help" => {
                return Err("用法: airmirror-wgc-helper --hwnd 0x1234 [--width 1280 --height 720] [--frames N] [--out frame.bmp|frame.raw]".into());
            }
            other => return Err(format!("未知参数: {other}")),
        }
    }
    if hwnd == 0 {
        return Err("必须提供 --hwnd".into());
    }
    if frames == 0 && out.is_some() {
        return Err("--frames 0 只用于 stdout 流式输出，不能与 --out 同用".into());
    }
    Ok(Options { hwnd, width, height, frames, out })
}

fn parse_hwnd(value: &str) -> std::result::Result<isize, String> {
    if let Some(hex) = value.strip_prefix("0x").or_else(|| value.strip_prefix("0X")) {
        isize::from_str_radix(hex, 16).map_err(|_| "hwnd 十六进制无效".into())
    } else {
        value.parse::<isize>().map_err(|_| "hwnd 无效".into())
    }
}

fn create_device() -> WinResult<(ID3D11Device, ID3D11DeviceContext, IDirect3DDevice)> {
    unsafe {
        let mut device: Option<ID3D11Device> = None;
        let mut context: Option<ID3D11DeviceContext> = None;
        D3D11CreateDevice(
            None,
            D3D_DRIVER_TYPE_HARDWARE,
            HMODULE::default(),
            D3D11_CREATE_DEVICE_BGRA_SUPPORT,
            None,
            D3D11_SDK_VERSION,
            Some(&mut device),
            None,
            Some(&mut context),
        )?;
        let device = device.ok_or_else(|| windows::core::Error::from(windows::Win32::Foundation::E_FAIL))?;
        let context = context.ok_or_else(|| windows::core::Error::from(windows::Win32::Foundation::E_FAIL))?;
        let dxgi: IDXGIDevice = device.cast()?;
        let inspectable = CreateDirect3D11DeviceFromDXGIDevice(&dxgi)?;
        let d3d_device: IDirect3DDevice = inspectable.cast()?;
        Ok((device, context, d3d_device))
    }
}

fn copy_frame(
    device: &ID3D11Device,
    context: &ID3D11DeviceContext,
    frame: &Direct3D11CaptureFrame,
) -> WinResult<(u32, u32, Vec<u8>)> {
    unsafe {
        let surface = frame.Surface()?;
        let access: IDirect3DDxgiInterfaceAccess = surface.cast()?;
        let texture: ID3D11Texture2D = access.GetInterface()?;
        let mut desc = D3D11_TEXTURE2D_DESC::default();
        texture.GetDesc(&mut desc);

        let mut staging_desc = desc;
        staging_desc.Usage = D3D11_USAGE_STAGING;
        staging_desc.BindFlags = 0;
        staging_desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ.0 as u32;
        staging_desc.MiscFlags = 0;
        let mut staging: Option<ID3D11Texture2D> = None;
        device.CreateTexture2D(&staging_desc, None, Some(&mut staging))?;
        let staging = staging.ok_or_else(|| windows::core::Error::from(windows::Win32::Foundation::E_FAIL))?;
        context.CopyResource(&staging, &texture);

        let mut mapped = D3D11_MAPPED_SUBRESOURCE::default();
        context.Map(&staging, 0, D3D11_MAP_READ, 0, Some(&mut mapped))?;
        let row_bytes = (desc.Width as usize) * 4;
        let mut pixels = vec![0u8; row_bytes * desc.Height as usize];
        for row in 0..desc.Height as usize {
            let src = (mapped.pData as *const u8).add(row * mapped.RowPitch as usize);
            let dst = pixels.as_mut_ptr().add(row * row_bytes);
            std::ptr::copy_nonoverlapping(src, dst, row_bytes);
        }
        context.Unmap(&staging, 0);
        Ok((desc.Width, desc.Height, pixels))
    }
}

fn scale_bgra(src: &[u8], sw: usize, sh: usize, dw: usize, dh: usize) -> Vec<u8> {
    if sw == dw && sh == dh {
        return src.to_vec();
    }
    let mut out = vec![0u8; dw * dh * 4];
    for y in 0..dh {
        let sy = y * sh / dh;
        let src_row = sy * sw * 4;
        let dst_row = y * dw * 4;
        for x in 0..dw {
            let sx = x * sw / dw;
            let s = src_row + sx * 4;
            let d = dst_row + x * 4;
            out[d..d + 4].copy_from_slice(&src[s..s + 4]);
        }
    }
    out
}

fn write_bmp(path: &str, width: usize, height: usize, bgra: &[u8]) -> std::io::Result<()> {
    let row = width * 4;
    let image_size = row * height;
    let file_size = 14 + 40 + image_size;
    let mut out = Vec::with_capacity(file_size);
    out.extend_from_slice(b"BM");
    out.extend_from_slice(&(file_size as u32).to_le_bytes());
    out.extend_from_slice(&[0, 0, 0, 0]);
    out.extend_from_slice(&54u32.to_le_bytes());
    out.extend_from_slice(&40u32.to_le_bytes());
    out.extend_from_slice(&(width as i32).to_le_bytes());
    out.extend_from_slice(&(height as i32).to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&32u16.to_le_bytes());
    out.extend_from_slice(&0u32.to_le_bytes());
    out.extend_from_slice(&(image_size as u32).to_le_bytes());
    out.extend_from_slice(&2835u32.to_le_bytes());
    out.extend_from_slice(&2835u32.to_le_bytes());
    out.extend_from_slice(&0u32.to_le_bytes());
    out.extend_from_slice(&0u32.to_le_bytes());
    // BMP 的 32 位 BI_RGB 行序为自下而上。
    for y in (0..height).rev() {
        let start = y * row;
        out.extend_from_slice(&bgra[start..start + row]);
    }
    std::fs::write(path, out)
}

fn write_raw(path: &str, data: &[u8]) -> std::io::Result<()> {
    let mut file = File::create(path)?;
    file.write_all(data)
}

fn capture(opts: &Options) -> std::result::Result<(), Box<dyn std::error::Error>> {
    unsafe {
        // 部分宿主已初始化 COM/WinRT；RPC_E_CHANGED_MODE 不应阻断采集。
        let _ = RoInitialize(RO_INIT_MULTITHREADED);
        let (device, context, d3d_device) = create_device()?;
        eprintln!("wgc stage: device ready");
        let factory: IGraphicsCaptureItemInterop =
            RoGetActivationFactory(&HSTRING::from("Windows.Graphics.Capture.GraphicsCaptureItem"))?;
        eprintln!("wgc stage: factory ready");
        let item: GraphicsCaptureItem =
            factory.CreateForWindow(HWND(opts.hwnd as *mut core::ffi::c_void))?;
        eprintln!("wgc stage: item ready");
        let native = item.Size()?;
        eprintln!("wgc stage: size {}x{}", native.Width, native.Height);
        if native.Width <= 0 || native.Height <= 0 {
            return Err(format!("窗口尺寸无效: {}x{}", native.Width, native.Height).into());
        }
        let target_w = if opts.width > 0 { opts.width } else { native.Width as usize };
        let target_h = if opts.height > 0 { opts.height } else { native.Height as usize };

        let pool = Direct3D11CaptureFramePool::CreateFreeThreaded(
            &d3d_device,
            DirectXPixelFormat::B8G8R8A8UIntNormalized,
            2,
            SizeInt32 { Width: native.Width, Height: native.Height },
        )?;
        eprintln!("wgc stage: frame pool ready");
        let session = pool.CreateCaptureSession(&item)?;
        eprintln!("wgc stage: session ready");
        let _ = session.SetIsCursorCaptureEnabled(false);
        let _ = session.SetIsBorderRequired(false);

        let (tx, rx) = mpsc::channel::<Direct3D11CaptureFrame>();
        let handler = windows::Foundation::TypedEventHandler::new(
            move |pool: windows::core::Ref<Direct3D11CaptureFramePool>, _args| {
                if let Ok(frame) = pool.unwrap().TryGetNextFrame() {
                    let _ = tx.send(frame);
                }
                Ok(())
            },
        );
        let token = pool.FrameArrived(&handler)?;
        session.StartCapture()?;

        eprintln!(
            "wgc item={}x{} target={}x{} hwnd=0x{:x}",
            native.Width, native.Height, target_w, target_h, opts.hwnd
        );
        let mut collected: Vec<Vec<u8>> = Vec::new();
        let infinite = opts.frames == 0;
        let deadline = Instant::now() + Duration::from_secs(15);
        let mut count = 0usize;
        let mut stdout = std::io::stdout();
        while infinite || count < opts.frames {
            if !infinite && Instant::now() >= deadline {
                break;
            }
            match rx.recv_timeout(Duration::from_millis(500)) {
                Ok(frame) => {
                    let (sw, sh, raw) = copy_frame(&device, &context, &frame)?;
                    let scaled = scale_bgra(&raw, sw as usize, sh as usize, target_w, target_h);
                    count += 1;
                    if opts.out.is_none() {
                        stdout.write_all(&scaled)?;
                        stdout.flush()?;
                    } else {
                        collected.push(scaled);
                    }
                    let _ = frame.Close();
                }
                Err(mpsc::RecvTimeoutError::Timeout) => continue,
                Err(mpsc::RecvTimeoutError::Disconnected) => break,
            }
        }
        let _ = pool.RemoveFrameArrived(token);
        let _ = session.Close();
        let _ = pool.Close();

        if count == 0 {
            return Err("未收到 WGC 帧".into());
        }
        eprintln!("wgc captured {count} frame(s)");
        if let Some(path) = &opts.out {
            if path.ends_with(".raw") {
                let mut all = Vec::with_capacity(collected.len() * target_w * target_h * 4);
                for frame in &collected {
                    all.extend_from_slice(frame);
                }
                write_raw(path, &all)?;
            } else {
                write_bmp(path, target_w, target_h, &collected[0])?;
            }
            eprintln!("wgc wrote {path}");
        }
        Ok(())
    }
}

fn main() {
    let opts = match parse_args() {
        Ok(opts) => opts,
        Err(message) => {
            eprintln!("{message}");
            std::process::exit(2);
        }
    };
    if let Err(error) = capture(&opts) {
        eprintln!("wgc helper failed: {error}");
        std::process::exit(1);
    }
}
