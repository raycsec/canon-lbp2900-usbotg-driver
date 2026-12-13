# Canon LBP2900 Android USB OTG + CAPT v1.0 Clean-Room Driver SDK

针对佳能 **Canon LBP2900 / LBP2900B / LBP3000** (`USB VID = 0x04A9`, `PID = 0x2676`) 编写的纯 Android 原生 USB OTG Host 传输层与 CAPT v1.0 / Hi-SCoA 光栅协议驱动库。无任何外部 `.so` 依赖，不依赖 Root 权限，直接通过 Android 标准 `android.hardware.usb` 接口与 `android.graphics.pdf.PdfRenderer` 驱动硬件打印。

## 1. 目录结构

- `lbp2900-driver/` — 标准 Android Studio Gradle Library Module (`io.cleanroom.lbp2900`)
  - `src/main/java/io/cleanroom/lbp2900/usb/AndroidUsbOtgDriver.java` — USB OTG 设备枚举、Android 5.0-15+ 动态权限请求、内核 `usblp` 抢占接管 (`claimInterface(..., true)`)、IEEE-1284 `GET_DEVICE_ID` / `GET_PORT_STATUS` / `SOFT_RESET` 控制传输、16 KB 分片 Bulk IN/OUT 双向传输。
  - `src/main/java/io/cleanroom/lbp2900/usb/Ieee1284DeviceId.java` — IEEE-1284 设备标识解析器 (`MFG:Canon;MDL:LBP2900;CMD:CAPT;`)。
  - `src/main/java/io/cleanroom/lbp2900/usb/UsbPrinterTransport.java` — 双向 USB 传输抽象接口（支持真机 USB OTG 与离线回环仿真测试）。
  - `src/main/java/io/cleanroom/lbp2900/capt/CanonLbp2900Driver.java` — CAPT v1.0 双向握手状态机 (`0xA1A1`, `0xA3A2`, `0xA2A0`, `0xE1A1`, `0xE0A3/A2/A4`, `0xE0A5`, `0xD0A9` 嵌套 `0xD0A0/A1/A2/A4`, `0xC0A0` 分带流控发送, `0xC0A4`, `0xE0A7`, `0xA0A8` 页计数收敛轮询, `0xE0A9`)。
  - `src/main/java/io/cleanroom/lbp2900/capt/HiScoaEncoder.java` — Hi-SCoA 二维行间垂直复制 + 一维游程 + 字面量混合条带压缩编码器（含可插拔 `BandCompressionStrategy` 扩展点与无损回环校验解码器）。
  - `src/main/java/io/cleanroom/lbp2900/capt/MonochromeRasterizer.java` — 600 DPI 内存安全分带光栅化与半色调引擎（支持 Floyd-Steinberg 误差扩散、8x8 Bayer 有序抖动、文档自适应阈值二值化，峰值内存仅 ~1.3 MB，彻底避免 A4 600 DPI 整页 128 MB Bitmap 导致的 Android OOM）。
  - `src/main/java/io/cleanroom/lbp2900/capt/CaptPaperSize.java` — 600 DPI 精确纸张几何参数（A4 `4736x6784` 可打印像素宽 32-bit 对齐、Letter、Legal、B5、A5、Executive）。
  - `src/main/res/xml/usb_device_filter.xml` — Canon LBP2900 (`vendor-id="1193" product-id="9846"`) 与 USB Printer Class (`class="7"`) OTG 自动挂载过滤表。
- `prebuilt/canon-lbp2900-usbotg-driver.jar` — 已通过 JDK 11 编译并通过协议/压缩/光栅回环测试的独立字节码包，可直接放入 `app/libs/` 使用。
- `docs/APK_DRIVER_AUDIT.md` — 上传 APK (`base (2).zip`) 的底层结构审计报告与 CAPT v1.0 协议帧说明。

## 2. 接入你的 Android 应用（两种方式任选）

### 方式 A：作为 Gradle 子模块引入（推荐，自带 Manifest 与 `usb_device_filter.xml`）

1. 将 `lbp2900-driver` 目录复制到你的 Android 工程根目录。
2. 在 `settings.gradle` 中添加：
   ```groovy
   include ':lbp2900-driver'
   ```
3. 在你主工程 `app/build.gradle` 中添加依赖：
   ```groovy
   dependencies {
       implementation project(':lbp2900-driver')
   }
   ```

### 方式 B：直接引入预编译 JAR

1. 将 `prebuilt/canon-lbp2900-usbotg-driver.jar` 放入 `app/libs/`。
2. 将 `lbp2900-driver/src/main/res/xml/usb_device_filter.xml` 复制到 `app/src/main/res/xml/usb_device_filter.xml`。
3. 在 `app/build.gradle` 添加 `implementation files('libs/canon-lbp2900-usbotg-driver.jar')`。

## 3. 主应用 Activity 的 USB OTG 清单配置（可选自动弹窗唤醒）

若希望手机插入 LBP2900 USB OTG 线时自动记忆授权并唤醒你的打印界面，在你的打印 `Activity` 上绑定 `@xml/usb_device_filter`：

```xml
<activity
    android:name=".PrintActivity"
    android:exported="true"
    android:launchMode="singleTop">
    <intent-filter>
        <action android:name="android.hardware.usb.action.USB_DEVICE_ATTACHED" />
    </intent-filter>
    <meta-data
        android:name="android.hardware.usb.action.USB_DEVICE_ATTACHED"
        android:resource="@xml/usb_device_filter" />
</activity>
```

## 4. 在你的 App 中调用驱动打印（工作线程示例）

```java
import android.content.Context;
import android.graphics.Bitmap;
import android.hardware.usb.UsbDevice;
import android.os.ParcelFileDescriptor;
import io.cleanroom.lbp2900.capt.CanonLbp2900Driver;
import io.cleanroom.lbp2900.capt.CaptPaperSize;
import io.cleanroom.lbp2900.capt.CaptPrintConfig;
import io.cleanroom.lbp2900.usb.AndroidUsbOtgDriver;
import java.util.List;

public void printToLbp2900(Context context, Bitmap documentBitmap) throws Exception {
    // 1. 扫描 USB OTG 总线上的佳能 LBP2900
    List<UsbDevice> printers = AndroidUsbOtgDriver.findConnectedPrinters(context, false);
    if (printers.isEmpty()) {
        throw new IllegalStateException("未检测到佳能 LBP2900 USB OTG 连接");
    }

    AndroidUsbOtgDriver usbTransport = new AndroidUsbOtgDriver(context, printers.get(0));

    // 2. 在后台线程同步请求 USB 权限（Android 12-15+ 已自动适配 FLAG_MUTABLE 显式广播）
    if (!usbTransport.requestPermissionBlocking(15_000)) {
        throw new SecurityException("用户未授予 USB OTG 访问权限");
    }

    // 3. 配置 600 DPI 打印参数并执行打印
    CaptPrintConfig config = new CaptPrintConfig()
            .setPaperSize(CaptPaperSize.A4)
            .setHalftoneMode(CaptPrintConfig.HalftoneMode.ADAPTIVE_THRESHOLD) // 文档推荐阈值模式，照片推荐 FLOYD_STEINBERG
            .setCopies(1)
            .setTonerDensity(3);

    try (CanonLbp2900Driver driver = new CanonLbp2900Driver(usbTransport)) {
        driver.printBitmap(documentBitmap, config, (page, total, bands, status, msg) -> {
            // 回调你的 UI 进度条或缺纸提示 (status.isPaperOut())
        });
    }
}
```

打印 PDF 文件时直接调用 `driver.printPdf(parcelFileDescriptor, config, listener)`；若你有外部预生成的 CAPT 原始流，也可直接调用 `driver.printRawCaptStream(inputStream, listener)`。
