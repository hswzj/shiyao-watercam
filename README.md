# 世耀工程相机（Watermark Camera）

一款轻量的 Android 水印相机：按下快门即在照片上烧录**天气、经纬度、地址、工程名称与时间**水印，用于施工记录、工程打卡、现场取证。

- 包名：`com.xiaohuang.watercam`
- 版本：12.7（versionCode 127）
- 最低支持：Android 7.0（API 24），targetSdk 34

## 功能

- **双水印样式**：施工记录样式（信息带）、打卡样式（角标），白/黑两套配色，可切换横竖构图。
- **地址格式化**：按 `市 + 县(区) + 路 + 门牌号 + 公司名` 输出，例如 `衡水市冀州区纬二路6号世耀工程`；同一时刻只保留**最近的一个地点**，自动去掉末尾「在XX附近」，不会把两个 POI 连成一句。
- **定位**：系统 `LocationManager` 取经纬度；逆地理优先用系统 `Geocoder`，字段不足时回退到 BigDataCloud，全部失败才显示“正在定位”。
- **天气**：Open-Meteo 为主，wttr.in 备用，取温度与天气现象。
- **拍摄与变焦**：前后摄切换、闪光灯、双指捏合变焦（1×～相机上限，双击 1×↔2×，切换摄像头复位 1×，成片跟随缩放，顶部圆形角标显示倍率）。
- **横竖屏所见即所得**：预览水印与成片位置一致（贴画面底边 3%）；16:9 横屏取景框贴前置摄像头侧、快门栏常驻充电口侧黑边；4:3 横屏取景框按物理屏幕正中定位；拍照按钮居黑边正中（76dp），翻转/分享加大并加粗；两种横屏之间直接翻转即时重排。
- **拍完就地确认**：不弹窗、不转场，画面尺寸与位置保持不变；快门原位变「确认」，左边「重拍」、右边「分享」，返回键等同重拍。
- **控制区**：每个按钮都带中文标签（闪光灯 / 设置 / 切换 / 分享），图标只做辅助；闪光灯开启时按钮整体变琥珀色，快门按下有内缩反馈。
- **可调项**：水印位置（九宫格）、字号、透明度、纸张比例、工程名文字、常用厂区准确地址锁定。
- **自动更新**：打开应用后台静默检查新版本——并行查询个人飞牛 NAS 更新源（`/vol1/1000/AppUpdate/shiyao-camera`，经 8088 端口只读 nginx 发布）与 GitHub Releases，取版本号最高者（同版本优先 NAS）；发现更高版本时弹窗展示更新日志，提供「立即更新 / 以后再说 / 忽略此版本」，绝不自动下载或安装；确认后由应用内后台下载 APK 并按清单 `sha256` / `SHA256SUMS.txt` 校验，再经 `PackageInstaller` 会话拉起系统确认页，由用户点安装。设置页也有「检查新版本」手动入口。

## 目录结构

```
AndroidManifest.xml           清单（权限、启动 Activity，v12.7 / versionCode 127）
java/com/xiaohuang/watercam/
  MainActivity.java           相机控制、变焦、横竖屏取景布局、拍照保存、UI 交互、更新流程
  UpdateChecker.java          NAS 更新源 + GitHub 双源检测、更新日志解析、版本比较、APK 下载与 SHA256 校验
  UpdateInstaller.java        PackageInstaller 会话安装更新包（兼容 vivo 等 ROM）
  InstallResultReceiver.java  接收系统安装会话回执并拉起确认页
  LocationHelper.java         定位、逆地理、地址归一化（poi/orgName/firstPlaceName）
  WatermarkRenderer.java      水印绘制（composeAddress 统一地址排版）
  Prefs.java                  参数持久化（含忽略版本记录）
res/
  drawable/                   按钮、卡片、图标、倍率角标等矢量 XML
  layout/                     主界面、设置弹窗、更新日志弹窗（含 zoomBadge）
  mipmap-*/ic_launcher.png    启动图标（5 档密度）
  values/                     字符串与主题
build.sh                      原构建脚本（build-tools 34 / android-34，兼容 Windows 本机）
build_local.sh                本机/CI 通用构建脚本（默认 build-tools 34 / android-34）
.github/workflows/            GitHub Actions 构建与发布流水线
```

## 构建

工程不使用 Gradle，直接用 SDK 命令行工具链打包：`aapt2 → javac → d8 → zipalign → apksigner`。

依赖：

- JDK 11 或 17
- Android SDK：`build-tools/34.0.0`、`platforms/android-34`

```bash
# 按本机 SDK / JDK 路径调整脚本顶部的 JAVA_HOME、SDK、BT
./build_local.sh                        # 输出 世耀工程相机-v12.7.apk
./build_local.sh 我的签名包.apk          # 或指定输出文件名
```

签名：脚本读取根目录的 `wmkey.jks`（alias `wmcam`）。**签名密钥不入库**；自行构建请生成自己的 keystore，并通过环境变量指定：`KS_PATH`、`KS_PASS`、`KEY_PASS`、`KEY_ALIAS`。密钥缺失时脚本仍会完成打包，但产物未签名、不能安装。

## 持续集成

`.github/workflows/build-apk.yml`：推送 `main`、推送 `v*` 标签或手动触发（Actions → Build APK → Run workflow）时，在 `ubuntu-latest` 上安装 JDK 17、build-tools 34.0.0、android-34，读取清单中的 `versionName` 生成 `shiyao-watercam-v{版本}.apk`；产物上传到 Actions Artifacts，并按版本号自动创建/更新同名 Release（仅在 APK 已签名时附带 APK 下载）。

签名需要仓库 Secrets（Settings → Secrets and variables → Actions）：

| Secret | 内容 |
| --- | --- |
| `KEYSTORE_BASE64` | `base64 -w0 wmkey.jks` 的输出 |
| `KS_PASS` | keystore 口令 |
| `KEY_PASS` | key 口令（与上面相同可省略，脚本会回退到 `KS_PASS`） |

没配密钥流水线也能跑通，只是产出未签名 APK，不能直接安装；此时 Release 只发更新说明，签名包请从本地构建获取。

## 使用

1. 授予相机与定位权限（仅使用期间允许定位）。
2. 设置中填写工程名称，选择水印样式、位置与配色。
3. 回到取景界面，等地址行不再显示“正在定位”后按下快门。
4. 确认页点 √ 保存，成片写入 `Pictures/水印相机/WM_yyyyMMdd_HHmmss.jpg`。
5. 有新版本时打开应用会弹出更新日志；点「立即更新」后自动下载并校验 APK，随后弹出系统安装确认页，点「安装」即可覆盖旧版（设置与照片保留）。点「忽略此版本」后不再重复提醒该版本，可在设置页手动重新检查。

## 已知限制

- 地址精确到路名/门牌号取决于系统逆地理返回的字段。部分机型在同一坐标只返回“省+市+区+镇+兴趣点”，此时会退化为 `市 + 区 + 兴趣点`，这是数据源限制，非应用 bug。
- 省电模式下后台定位可能被系统限制，建议现场保持应用在前台。
- 无 root 环境下无法自动注入多指手势做真机自动化验证；变焦链路已通过双击 1×↔2× 实拍对照核验预览与成片一致。

## 许可

仅供学习与自用。第三方图标与素材版权归原作者所有。
