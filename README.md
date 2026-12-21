# 领普触屏开关S2自定义背景图片

在线生成器（GitHub Pages）：https://youyoudezhuzhu.github.io/linptech-s2dw3-custom-image/

## 两种用法

### A. 本地一键版（推荐：登录 → 筛选面板 → 一键推送）

GitHub Pages 是纯静态站点，浏览器直连小米云会被 CORS 拦截，且小米 OAuth 的
redirect_uri 固定为 `http://homeassistant.local:8123`，所以「米家登录 + 推送」
必须由本机服务代理。运行仓库里的 `server.py`（仅 Python 标准库）：

1. Windows 双击 `一键启动.bat`（或命令行 `python server.py`），自动打开
   `http://127.0.0.1:18089/`
2. 在页面点「登录米家（扫码授权）」，用米家 App 扫码；授权后浏览器跳到
   `homeassistant.local:8123/?code=…` 页面打不开没关系，把地址栏整条网址
   粘贴回页面完成登录（若已把 `homeassistant.local` 加入 hosts 指向本机，
   服务会在 8123 自动捕获登录，可跳过粘贴）
3. 上传图片并裁剪（比例固定 3:4）：选图后页面即自动按
   「原图 → 缩小 → 色阶量化」阶梯适配压缩，选第一个 ≤98.5KB 的档位
   （设备实测上限约 100KB，108KB 会被拒并回滚旧主题）并上传到本地服务，
   全程无需手动导出 theme.bin（页面上的下载按钮仅供手动部署方式）
4. 登录后设备列表**只显示领普触屏面板**（`linp.switch.s2dw3` 等 S2 系列），
   勾选要推送的面板，点「一键推送主题到选中面板」
5. 服务用自签 HTTPS 把 `theme.bin` 放在局域网地址（如
   `https://192.168.31.x:8443/theme.bin`，实测设备接受自签证书；HTTP 不行），
   并通过小米云把该地址写入所选面板的「屏幕功能配置-主题地址」
   （MiOT siid=11, piid=7），回读确认不回滚才算成功

安全说明：token 只保存在本机 `tokens.json`（已加入 .gitignore，请勿提交/外传）；
UI 只绑定 127.0.0.1；8443 端口只提供这一个 theme.bin 文件。
自签证书生成需要 `openssl` 命令（Git for Windows 自带；证书文件 cert.pem/key.pem
也在 .gitignore 中）。没有 openssl 时，推送会报错，可改用下面的 Pages 手动流程。

### A2. Windows APP 版（推荐给非技术用户）

在 GitHub Release 下载 `LinptechTheme.exe`（单文件，约 14MB，无需安装 Python），
双击运行后会自动在浏览器打开一键页面：

1. 首次运行会弹一次 Windows 管理员确认（UAC），允许后会把
   `homeassistant.local` 写入 hosts，使小米授权跳转能被自动捕获；
   拒绝也无妨，仍可用页面里的「粘贴网址」方式登录。
2. 其余流程与本地一键版完全相同（扫码登录 → 只列领普触屏面板 → 裁剪自动压缩 → 一键推送）。
3. 登录 token、证书等保存在 `%LOCALAPPDATA%\LinptechTheme\`，请勿外传。
4. 命令行窗口保持打开即表示服务在运行，关掉窗口即退出。推送时面板需要能拉取
   本机局域网的 `https://<本机IP>:8443/theme.bin`（自签证书，设备实测接受）。

从源码自行编译：`pip install pyinstaller cryptography` 后运行
`pyinstaller --onefile --console --name LinptechTheme --add-data "index.html;." --collect-all cryptography server.py`
（仓库内已附 `LinptechTheme.spec`，直接 `pyinstaller LinptechTheme.spec` 亦可）。

### A3. 安卓 APP 版

在 GitHub Release 下载 `LinptechTheme.apk` 直接安装（约 67KB，Android 8.0+），
手机上即可完成全部流程，无需电脑：

1. 打开 App 点「登录米家（扫码授权）」，在 App 内置页面完成小米账号登录/授权；
   授权跳转会被 App 自动拦截取码完成登录（同一部手机不能自己扫自己屏幕上的码，
   用账号密码或短信验证码登录即可；页面也保留了「粘贴网址」兜底）。
2. 登录后只列出该米家账号里的领普触屏面板（S2 系列），勾选要换的面板。
3. 选照片裁剪即可：页面自动适配并压缩到设备上限（≤98.5KB）后直接点
   「一键推送主题到选中面板」，不需要接触 theme.bin 文件。主题文件由手机本机局域网 HTTPS 服务
   （`https://<手机IP>:8443/theme.bin`，一次性自签证书）供面板拉取，
   推送后请保持 App 打开、手机与面板在同一局域网。
4. 登录 token 只保存在手机本机（`allowBackup=false`），请勿外传。

从源码编译：需 JDK 17 与 Android SDK（见 `android/app/build.gradle`），
在 `android/` 目录运行 `gradlew :app:assembleRelease` 生成未签名 APK，
再用 `apksigner` 签名即可（原生 Java + 系统 WebView，无第三方依赖；
`assets/server.p12` 为一次性自签证书，密码在 `MainActivity.java` 中，
因设备不校验该证书名称/链，任何自签证书均可）。

### B. GitHub Pages 纯生成器（手动三步）

1. 使用本生成器，生成 `theme.bin` 文件（已自动压缩到设备上限内）
2. 部署到任意设备可以访问的 https 服务器，要求文件名一定是 `theme.bin`
   （例如把文件提交到本仓库，Pages 地址即
   `https://youyoudezhuzhu.github.io/linptech-s2dw3-custom-image/theme.bin`，
   提交后等约 1 分钟生效）
3. 使用中枢网关自动化极客版或 HA，写入URL到“屏幕功能配置-主题地址”字段。
4. 在设备上验证效果。

提示：设备在拉取失败时会**自动回滚**到上一个主题地址；本页导出的文件若仍被拒，
多半是体积超过设备约 100KB 的上限，页面会自动降档重压。同一个 URL 换了新文件内容
时设备不会重新拉取，需先把主题地址切到别的地址再切回。

---

### theme.bin 格式说明

#### 1. 总体结构

文件由三部分组成：

1. 16 字节头部
2. zlib 压缩数据流
3. 0~3 字节 `0x00` 对齐填充

#### 2. Header 字段定义（小端）

| 偏移 | 字段 | 含义 |
|---|---|---|
| `0x00` | `u32[0]` | 文件校验和 |
| `0x04` | `u32[1]` | 解压后原始数据长度（raw_len） |
| `0x08` | `u32[2]` | payload 长度（zlib + padding） |
| `0x0C` | `u32[3]` | 保留字段，当前样本为 `0` |

`u32[0]` 的计算方式：

```c
uint32_t chk = 0;
for (size_t i = 4; i < file_size; i++) {
    chk += file[i];
}
u32[0] = chk; // little-endian 存储
```

注意：
- 计算范围包含 `u32[1]`、`u32[2]`、`u32[3]`、zlib 数据、padding。
- 不包含 `u32[0]` 自身的 4 字节。

#### 3. 图片数据内容

zlib 解压后的原始数据为RGB565 LE格式的原始像素数据：分辨率：`240 x 320`，长度：`153600`字节。

#### 5. padding长度计算

```text
pad_len = (4 - (zlib_len % 4)) % 4
payload_len = zlib_len + pad_len
u32[2] = payload_len
file_size = 16 + payload_len
```

---

### 部分官方主题URL

https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/hy/theme.bin  
https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/yyyl/theme.bin  
https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/xnd/theme.bin  
https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/by/theme.bin  
https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/zcjb/theme.bin  
https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/zgj/theme.bin  
https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/my/theme.bin  
https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/ls/theme.bin  
https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/dx/theme.bin  
https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/lr/theme.bin  
https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/cd/theme.bin  
https://s2dw.ks3-cn-shanghai.ksyuncs.com/v1/czxq/theme.bin  
