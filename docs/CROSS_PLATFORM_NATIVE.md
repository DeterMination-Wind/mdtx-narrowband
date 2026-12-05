# 全平台 C++20 原生加速库构建与零依赖说明

`native/` 目录包含完整的 C++20 原生加速源码、自包含第三方压缩库（**`lz4` v1.9.4** 与 **`zlib` v1.3.1**）、跨平台构建脚本、Android NDK CMake 配置与单元测试套件。

---

## 一、零外部动态依赖设计

为了让服务端 JAR 能在任意 Linux（CentOS / Ubuntu / Debian / Alpine glibc 兼容层 / Docker 精简镜像）与 Windows 宿主机上**免安装系统库开箱运行**：

1. **压缩库源码静态编入**：`native/third_party/lz4/`（v1.9.4）与 `native/third_party/zlib/`（v1.3.1）直接随 C++20 JNI 模块编译进同一个共享库（`libmdtx_native.so` / `mdtx_native.dll`），不动态链接宿主机的 `liblz4.so` 或 `libz.so`。
2. **Windows 静态运行时**：MinGW-w64 交叉编译启用 `-static -static-libgcc -static-libstdc++`，生成的 `mdtx_native.dll` 仅依赖 Windows 系统自带 `KERNEL32.dll` / `msvcrt.dll`。
3. **自动多目录提取**：`NativeAccel.loadLibrary()` 优先按 `META-INF/native/<os>-<arch>/<lib>` 从 JAR 提取，依次尝试 `java.io.tmpdir`、`~/.cache/mdtx-native`、`./.mdtx-native`，兼容 `/tmp` 挂载 `noexec` 的生产 Linux 服务器。

---

## 二、预编译二进制清单（已随仓库附带并内嵌于发布 JAR）

| 平台 | 仓库内路径 | JAR 内嵌资源路径 |
| :--- | :--- | :--- |
| Linux x86_64 | `native/build/linux-x86_64/libmdtx_native.so` | `/META-INF/native/linux-x86_64/libmdtx_native.so` |
| Linux ARM64 (`aarch64`) | `native/build/linux-aarch64/libmdtx_native.so` | `/META-INF/native/linux-aarch64/libmdtx_native.so` |
| Windows x86_64 | `native/build/windows-x86_64/mdtx_native.dll` | `/META-INF/native/windows-x86_64/mdtx_native.dll` |

---

## 三、本地与交叉编译命令

### 1. Linux x86_64（本机编译）
```bash
cd native
./build.sh --target linux-x86_64
```

### 2. Linux ARM64（交叉编译，需 `aarch64-linux-gnu-g++`）
```bash
cd native
./build.sh --target linux-aarch64
```

### 3. Windows x86_64（交叉编译，需 `x86_64-w64-mingw32-g++`）
```bash
cd native
./build.sh --target windows-x86_64
```

### 4. Android NDK（`arm64-v8a` / `armeabi-v7a`）
配置 `ANDROID_NDK_HOME` 后执行：
```bash
cd native
./build-android.sh
```
或直接通过 `native/CMakeLists.txt` 集成到 Android Gradle `externalNativeBuild` 中。

---

## 四、GitHub Actions 全平台自动化构建

仓库 `.github/workflows/build-native.yml` 已配置 Linux x86_64、Linux ARM64、Windows x86_64 与 Android NDK 的自动化构建与制品上传流水线，提交源码后可直接产出全平台二进制并校验零外部依赖。
