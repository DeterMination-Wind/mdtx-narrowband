# 原生加速库（C++20 JNI）与零依赖说明

插件内的 `libmdtx_native` 把 **lz4 v1.9.4**（fast + HC）与 **zlib v1.3.1** 静态编入同一个动态库，运行时通过 JNI 直接对 `DirectByteBuffer` 做压缩/解压，宿主机无需安装任何 `liblz4` / `zlib`。

## 一、平台矩阵

| 平台 | 资源路径（JAR 内） | 编译方式 | 外部依赖 |
| :--- | :--- | :--- | :--- |
| Linux x86_64 | `META-INF/native/linux-x86_64/libmdtx_native.so` | `g++`，`-march=x86-64-v2` | 零 |
| Linux ARM64 | `META-INF/native/linux-aarch64/libmdtx_native.so` | `aarch64-linux-gnu-g++` | 零 |
| Windows x86_64 | `META-INF/native/windows-x86_64/mdtx_native.dll` | `x86_64-w64-mingw32-g++` + `-static-libgcc -static-libstdc++` | 零（无 MinGW DLL 依赖） |
| 其他平台 | — | — | 自动回退纯 Java `lz4-java` |

## 二、构建

```bash
bash native/build.sh              # 构建三平台 + 运行 ASan/LSan/UBSan 自测
bash native/build.sh --lib-only   # 只构建动态库，跳过自测
```

产物：

```text
native/build/linux-x86_64/libmdtx_native.so
native/build/linux-aarch64/libmdtx_native.so
native/build/windows-x86_64/mdtx_native.dll
native/build/jar-resources/META-INF/native/...   # 供 build_plugin.sh 暂存
```

依赖工具链：`g++`、`g++-aarch64-linux-gnu`、`g++-mingw-w64-x86-64`（Ubuntu 上 `apt install` 即可；CI 见 `.github/workflows/build-native.yml`）。

`native/build.sh` 会同时编译 `mdtx_physics.cpp` / `mdtx_pathfinder.cpp`（供其他项目复用），本插件只调用 codec 与 ABI 相关导出。

## 三、加载与热重载安全

`NativeAccel.init()`：

1. 读取 `-Dmdtx.native.path`（显式路径）或按 `os.name`/`os.arch` 选择 JAR 内资源；
2. 把库写到 `File.createTempFile("libmdtx_netopt_", suffix)` 的**唯一临时文件**（优先 `java.io.tmpdir`，失败退到 `~/.cache/mdtx-netopt`、`./.mdtx-netopt`）；
3. `System.load(...)` 后校验 `nativeGetAbiVersion() == 1`，并跑一次 codec 冒烟测试；
4. `disable()` 时删除临时文件（Windows 上若仍被映射则 `deleteOnExit()`）。

唯一临时路径保证 ScriptAgent 反复 `sa reload`（每次新建 `URLClassLoader`）不会触发 `Native Library already loaded in another classloader`。

## 四、熔断与回退

- `NativeCodec` 连续失败 `CIRCUIT_BREAKER_THRESHOLD=3` 次后熔断，改用纯 Java `lz4-java`，直到下次 `enable()`；
- 加载失败只打印一条 warning，不影响插件其余功能；
- 可通过 `-Dmdtx.native.enabled=false` 完全禁用原生层。

## 五、JNI 接口

| 导出 | 说明 |
| :--- | :--- |
| `nativeGetAbiVersion()` | ABI 版本（当前 `1`） |
| `lz4CompressDirect(src, srcOff, srcLen, dst, dstOff, dstCap, mode, level)` | `mode=0` fast / `mode=1` HC，返回写入字节数 |
| `lz4DecompressDirect(...)` | 解压到目标缓冲，做长度边界校验 |
| `zlibCreateDeflater/Inflater` + `zlibDeflate/InflateChunk` | 流式 deflate/inflate（供扩展使用） |

C++ 侧使用 `-fno-exceptions -fno-rtti -fvisibility=hidden`，所有导出显式标记，避免符号污染。
