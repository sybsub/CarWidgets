# CarWidgets — 车机桌面小组件

为吉利 GKUI / ECarX 车机（Android 5.1 / API 22）设计的两个极轻量桌面小组件：**定位天气** 与 **日历农历**。无常驻服务、不依赖 Gradle、无第三方 SDK，最终 APK 约 500 KB。

## 效果预览

![天气与日历卡片](docs/preview_effect.png)

| 天气卡 | 日历卡 |
| :---: | :---: |
| ![天气](docs/preview_weather.png) | ![日历](docs/preview_calendar.png) |

卡片规格为 **1 列 × 2 行（180 × 240 dp）**，按 360 × 480 px 布局，直角半透明背景 + 淡色描边，贴合车机桌面风格。

## 功能

### 天气卡
- 按**经纬度**请求 [Open-Meteo](https://open-meteo.com/)（无需 API Key），一次取齐 15 项气象数据：温度、天气代码、湿度、体感、降水、云量、海平面气压、地面气压、风速、风向、阵风、短波辐射、直射辐射、散射辐射、昼夜。
- 28 个独立 WMO 天气图标，长天气文案（如"雷阵雨伴大冰雹"）完整显示不截断。
- 定位四级链：系统 last-known → 主动请求 → 旧定位 → IP 兜底；区级地名（如"北京 · 西城区"）反查，繁体自动转简体。
- 底部状态行明确区分：实时 / 未联网 / 无法定位 / 网络异常 / 正在获取，绝不停在"获取中"。
- 点城市行进入设置，点卡片其余区域强制刷新。

### 日历卡
- 完全离线，读系统时间用内置农历库计算：公历、农历、干支、节日、宜忌。
- 宜/忌按整词排成最多两行，放不下的整项丢弃，不拆字、不加省略号。
- 系统日期异常（早于 2026 或晚于 2040）时公历照常显示，农历区留空并提示"日期未校准"，校时后自动恢复。

### 刷新规则（可在设置页调整）
所有刷新都是**定位 + 天气同步**。三个参数：

| 参数 | 范围 | 默认 | 含义 |
| :--- | :--- | :--- | :--- |
| 检查间隔 minTime | 1–30 分 | 2 分 | 全局闸门；不足此间隔除手动外一律跳过，连位置都不取 |
| 位移阈值 minDistance | 0.5–5 km | 2 km | 闸门过后取一次位置，位移达标才刷新 |
| 最长增量 maxRefresh | 15–120 分 | 15 分 | 最长刷新间隔 = 检查间隔 + 此增量，到点无条件刷新 |

其他触发：开机、亮屏、无网→有网、手动点卡片（跳过所有闸门）。

## 目标环境与安装

- 目标设备：GKUI19 / Android 5.1（API 22）车机，也兼容普通 Android 5.1+ 手机。
- 到本仓库 **Releases** 页下载最新 APK（由 GitHub Actions 自动构建发布），安装后在桌面小组件列表里选择"定位天气"和"日历农历"添加。
- 首次定位若不准，可在天气卡上点城市名进入设置，手动输入经纬度；也可点"恢复自动定位"回到系统定位。

## 从源码构建

无需 Gradle，直接用 Android SDK 命令行工具 + JDK 17：

```bash
# 脚本会自动探测常见 SDK / JDK 路径；也可显式设置环境变量
export ANDROID_SDK_ROOT=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk
bash build.sh
```

产物在 `build/CarWidgets.apk`。`make_preview.py` 用于重新生成 `docs/` 下的预览图（需要 Python + Pillow）。

构建流程：`aapt2 compile → aapt2 link → javac → d8 → 打包 dex → zipalign → apksigner`。

## 数据来源与许可

- 天气：[Open-Meteo](https://open-meteo.com/)，CC BY 4.0 数据许可，无 Key。
- 农历：内置 [6tail/lunar-java](https://github.com/6tail/lunar-java)（MIT）的 Java 源码，版权归原作者所有，详见该项目 LICENSE。
- 本项目代码采用 [MIT License](LICENSE)。

## 隐私

不上传任何个人数据；仅向 Open-Meteo 发送经纬度用于取天气，定位与天气结果只存在本机 `SharedPreferences`。
