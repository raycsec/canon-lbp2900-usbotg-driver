# 上传 APK (`base (2).zip`) 驱动结构审计与 LBP2900 USB OTG 实现说明

## 1. 上传包 (`base (2).zip`) 实际文件审计结论

对上传的 APK (`com.dynamixsoftware.printershare` v11.22.0，共 184 个条目) 进行结构检查后，确认以下事实：

1. **无任何佳能 LBP2900 `.so` 原生库或外部驱动二进制文件**：
   - 该 APK 根目录**不存在 `lib/` 目录**。
   - `assets/data/` 下仅包含 4 个其他品牌打印机的型号列表文件：`drv_escpr.dat` (Epson ESC/P-R)、`drv_gutenprint.dat` (Gutenprint IJS)、`drv_hplip.dat` (HP HPLIP)、`drv_splix.dat` (Samsung/Xerox SpliX QPDL)，**均与佳能 LBP2900 无关**。
   - `assets/data/lib_pdfrender_*` 内含的 `libpdfrenderJNI.so` 仅为旧版 Android 5/6/7 的 PDF 渲染 JNI 封装（在 Android 5.0 / API 21+ 上，系统原生 `android.graphics.pdf.PdfRenderer` 已直接内置 PDF 高清光栅化能力，无需任何 `.so`）。
2. **无独立的 Android USB OTG 内核或 `.so` 驱动**：
   - Android 系统通过 Linux 内核 `usbfs` 与系统服务 `android.hardware.usb.UsbManager` 直接在用户态暴露 USB Host 端点。
   - 原包中的 `res/xml/usb_device_filter.xml` 仅声明了标准 USB 打印机设备类 `USB_CLASS_PRINTER` (`class="7"`)。
3. **商业专有代码边界**：
   - 原包将佳能 CAPT 协议标记为 `internal|||generic_capt`，直接耦合在其商业授权闭源 `classes.dex` 内部，并非独立驱动库文件。为保障代码合规与工程可维护性，本驱动包**未提取或复制任何商业软件专有字节码**，而是严格依据 Android 官方 `android.hardware.usb` 规范与公开开源的 Canon CAPT v1.0 / Hi-SCoA 协议规范（参考 `agalakhov/captdriver`、`mounaiban/captdriver` 与 `canon-LBP2900-for-macOS` 公开协议文档）从零洁净室（Clean-Room）重写。

## 2. Canon LBP2900 USB OTG 与 CAPT v1.0 关键硬件握手要点

在自行开发上层 App 时，以下硬件特性已由本驱动包自动处理，调试真机时可重点关注：

1. **USB 硬件标识与端点要求**：
   - Vendor ID: `0x04A9` (`1193`, Canon Inc.)
   - Product ID: `0x2676` (`9846`, LBP2900 / LBP2900B)
   - 接口类型：`bInterfaceClass = 0x07` (`USB_CLASS_PRINTER`)，必须同时认领 **Bulk OUT**（主机发指令与光栅条带）与 **Bulk IN**（主机读打印机状态帧）。
   - **排空 Bulk IN 规则**：LBP2900 固件要求每一条握手/状态查询指令（如 `0xA1A1`, `0xE0A0`, `0xA0A8`, `0xE0A5`, `0xE0A7`）发出后，主机必须把对应的 Bulk IN 响应帧完整读空（先读头部解析 `[2..3]` 处的 16-bit LE 总帧长，再读完剩余字节），否则打印机 USB 控制器会挂死直至断电重启。
2. **规避 LBP2900 页尾死循环 Bug (`0xA0A8` 扩展状态策略)**：
   - LBP2900 固件在页状态变化时不会置位基本状态 (`0xE0A0`) 中的 `XSTATUS_CHNG` 标志位，而页进度计数器（`page_decoding` / `page_printing` / `page_out` / `page_completed`，位于 `0xA0A8` 响应帧偏移 `14..21` 字节）仅存在于扩展状态帧中。
   - 本驱动采用 `queryExtendedStatus()` (`0xA0A8`) 直接轮询（100 ms 间隔 + 有界超时保护），同时检测 `STATUS0` bit 1 与 `STATUS1` bit 14 的缺纸标志 (`isPaperOut()`) 以及 `STATUS0` bit 3 的缓存满标志 (`isBufferFull()`)。
3. **600 DPI 纸张宽度对齐与空白页防护**：
   - 若下发的光栅高度超过当前纸张可打印区高度，LBP2900 会吐出一张白纸并闪烁红灯挂起。`CaptPaperSize.A4` 已严格锁定为 `4736 x 6784`（32 像素/4 字节对齐，四周留出约 5 mm 物理边距），完美适配 LBP2900 硒鼓幅面。
