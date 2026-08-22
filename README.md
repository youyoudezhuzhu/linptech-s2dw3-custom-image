# 领普触屏开关S2自定义背景图片

https://youyoudezhuzhu.github.io/linptech-s2dw3-custom-image/

1. 使用本生成器，生成 `theme.bin` 文件
2. 部署到任意设备可以访问的https服务器，要求文件名一定是`theme.bin`
3. 使用中枢网关自动化极客版或HA，写入URL到“屏幕功能配置-主题地址”字段。
4. 在设备上验证效果。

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

