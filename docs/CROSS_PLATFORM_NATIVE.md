# 原生加速库（C++20 JNI）与零依赖说明

插件内置的 `libmdtx_native` 将 **lz4 v1.9.4**（fast + HC）与 **zlib v1.3.1** 静态编入同一个动态库，运行时通过 JNI 直接对 `DirectByteBuffer` 执行压缩与解压，宿主机无需额外安装 `liblz4` 或 `zlib`。

## 一、平台矩阵

| 平台 | 资源路径（JAR 内） | 编译方式 | 外部依赖 |
| :--- | :--- | :--- | :--- |
| Linux x86_64 | `META-INF/native/linux-x86_64/libmdtx_native.so` | `g++`，`-march=x86-64-v2` | 零 |
| Linux ARM64 | `META-INF/native/linux-aarch64/libmdtx_native.so` | `aarch64-linux-gnu-g++` | 零 |
| Windows x86_64 | `META-INF/native/windows-x86_64/mdtx_native.dll` | `x86_64-w64-mingw32-g++` + `-static-libgcc -static-libstdc++` | 零（无 MinGW DLL 依赖） |
| 其他平台 | — | — | 自动回退纯 Java `lz4-java` |

## 二、构建

```bash
bash native/build.sh              # 构建三平台动态库并运行 ASan/LSan/UBSan 自测
bash native/build.sh --lib-only   # 仅构建动态库，跳过自测
```

构建产物：

```text
native/build/linux-x86_64/libmdtx_native.so
native/build/linux-aarch64/libmdtx_native.so
native/build/windows-x86_64/mdtx_native.dll
native/build/jar-resources/META-INF/native/...   # 供 build_plugin.sh 暂存打包
```

依赖工具链：`g++`、`g++-aarch64-linux-gnu`、`g++-mingw-w64-x86-64`（在 Ubuntu 环境下可通过 `apt install` 直接安装；CI 配置见 `.github/workflows/build-native.yml`）。

`native/build.sh` 会一并编译 `mdtx_physics.cpp` 与 `mdtx_pathfinder.cpp`（供其他项目复用），本插件仅调用 codec 与 ABI 相关导出符号。

## 三、加载与热重载安全

`NativeAccel.init()` 的执行流程如下：

1. 读取 `-Dmdtx.native.path`（显式指定路径），或根据 `os.name` / `os.arch` 选择 JAR 内嵌资源。
2. 将动态库写入 `File.createTempFile("libmdtx_netopt_", suffix)` 生成的**唯一临时文件**（优先使用 `java.io.tmpdir`，失败时依次回退至 `~/.cache/mdtx-netopt` 与 `./.mdtx-netopt`）。
3. 调用 `System.load(...)` 后校验 `nativeGetAbiVersion() == 1`，并执行一次 codec 冒烟测试。
4. `disable()` 时清理临时文件（Windows 环境下若文件仍被映射，则通过 `deleteOnExit()` 延迟删除）。

使用唯一临时路径可确保 ScriptAgent 反复执行 `sa reload`（每次新建 `URLClassLoader`）时，不会触发 `Native Library already loaded in another classloader` 异常。

## 四、熔断与回退

- `NativeCodec` 连续失败达到 `CIRCUIT_BREAKER_THRESHOLD=3` 次后触发熔断，改用纯 Java `lz4-java`，直至下次 `enable()` 重置。
- 原生库加载失败时仅输出一条 warning 日志，不影响插件其余功能。
- 可通过 `-Dmdtx.native.enabled=false` 完全禁用原生层。

## 五、JNI 接口

| 导出函数 | 说明 |
| :--- | :--- |
| `nativeGetAbiVersion()` | 返回 ABI 版本号（当前为 `1`） |
| `lz4CompressDirect(src, srcOff, srcLen, dst, dstOff, dstCap, mode, level)` | `mode=0` 为 fast / `mode=1` 为 HC，返回写入字节数 |
| `lz4DecompressDirect(...)` | 解压至目标缓冲区，并执行长度边界校验 |
| `zlibCreateDeflater/Inflater` + `zlibDeflate/InflateChunk` | 流式 deflate / inflate 接口（供扩展使用） |

C++ 侧启用 `-fno-exceptions -fno-rtti -fvisibility=hidden`，所有导出符号均显式标记，避免符号污染。
