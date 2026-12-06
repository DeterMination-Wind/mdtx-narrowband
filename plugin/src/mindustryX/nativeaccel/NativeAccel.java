package mindustryX.nativeaccel;

import arc.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.Cleaner;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hot-reload-safe native acceleration loader for mdtx-netopt plugin JAR.
 * Extracts META-INF/native/<os>-<arch>/<lib> to a unique temp file per ClassLoader so
 * repeated ScriptAgent `sa reload` across fresh URLClassLoaders never triggers
 * "Native Library already loaded in another classloader".
 */
public final class NativeAccel{
    public static final int EXPECTED_ABI_VERSION = 1;

    public static final int MDTX_OK        =  0;
    public static final int MDTX_ERR_NULL  = -1;
    public static final int MDTX_ERR_RANGE = -2;
    public static final int MDTX_ERR_BUF   = -3;
    public static final int MDTX_ERR_CODEC = -4;
    public static final int MDTX_ERR_STATE = -5;

    public static final int CIRCUIT_BREAKER_THRESHOLD = 3;

    static final Cleaner CLEANER = Cleaner.create();

    private static volatile boolean initialized = false;
    private static volatile boolean available = false;
    private static volatile boolean codecEnabled = false;
    private static volatile File extractedLibFile = null;
    private static volatile String unavailableReason = null;

    private static final AtomicInteger codecConsecutiveFailures = new AtomicInteger(0);

    private NativeAccel(){
    }

    public static native int nativeGetAbiVersion();

    public static synchronized boolean init(){
        if(initialized) return available;
        initialized = true;

        String propEnabled = System.getProperty("mdtx.native.enabled", "true");
        if("false".equalsIgnoreCase(propEnabled) || "0".equals(propEnabled)){
            unavailableReason = "disabled via system property";
            return false;
        }

        try{
            loadUniqueLibrary();
            int abi = nativeGetAbiVersion();
            if(abi != EXPECTED_ABI_VERSION){
                throw new IllegalStateException("ABI mismatch: expected " + EXPECTED_ABI_VERSION + ", got " + abi);
            }
            runCodecSmokeTest();
            available = true;
            codecEnabled = true;
            logInfo("[MDTX-NetOpt] Native C++20 liblz4 acceleration active (ABI=" + abi + ", lib=" +
                (extractedLibFile != null ? extractedLibFile.getName() : "external") + ")");
        }catch(Throwable t){
            available = false;
            codecEnabled = false;
            unavailableReason = t.getClass().getSimpleName() + ": " + t.getMessage();
            cleanupTempLib();
            logWarn("[MDTX-NetOpt] Native acceleration unavailable (" + unavailableReason + "), falling back to pure Java lz4-java.");
        }
        return available;
    }

    /** Cleans up the extracted temp native library file on plugin disable/unload. */
    public static synchronized void unload(){
        codecEnabled = false;
        available = false;
        cleanupTempLib();
    }

    private static void cleanupTempLib(){
        File f = extractedLibFile;
        extractedLibFile = null;
        if(f != null && f.exists()){
            // On Linux, unlinking an open .so is safe and removes the directory entry immediately;
            // on Windows, deleteOnExit() cleans it up at JVM exit if still mapped.
            if(!f.delete()){
                f.deleteOnExit();
            }
        }
    }

    private static boolean isAndroid(){
        String vm = System.getProperty("java.vm.name", "").toLowerCase(Locale.ROOT);
        String vendor = System.getProperty("java.vendor", "").toLowerCase(Locale.ROOT);
        return vm.contains("dalvik") || vm.contains("art") || vendor.contains("android");
    }

    private static String detectOs(){
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if(osName.contains("win")) return "windows";
        if(osName.contains("mac") || osName.contains("darwin")) return "macos";
        if(osName.contains("linux") || osName.contains("unix")) return "linux";
        return osName;
    }

    private static String detectArch(){
        String osArch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if(osArch.equals("amd64") || osArch.equals("x86_64")) return "x86_64";
        if(osArch.equals("aarch64") || osArch.equals("arm64")) return "aarch64";
        return osArch;
    }

    private static String detectLibSuffix(String os){
        if("windows".equals(os)) return ".dll";
        if("macos".equals(os)) return ".dylib";
        return ".so";
    }

    private static String detectResourcePath(String os, String arch){
        String libName = "windows".equals(os) ? "mdtx_native.dll"
            : ("macos".equals(os) ? "libmdtx_native.dylib" : "libmdtx_native.so");
        return "/META-INF/native/" + os + "-" + arch + "/" + libName;
    }

    private static void loadUniqueLibrary() throws Throwable{
        String explicitPath = System.getProperty("mdtx.native.path");
        if(explicitPath != null && !explicitPath.isEmpty()){
            System.load(explicitPath);
            return;
        }

        if(isAndroid()){
            System.loadLibrary("mdtx_native");
            return;
        }

        String os = detectOs();
        String arch = detectArch();
        String suffix = detectLibSuffix(os);
        String resourcePath = detectResourcePath(os, arch);

        byte[] libBytes;
        try(InputStream in = NativeAccel.class.getResourceAsStream(resourcePath)){
            if(in == null){
                throw new UnsatisfiedLinkError("Native resource not found in plugin JAR: " + resourcePath);
            }
            libBytes = in.readAllBytes();
        }

        // Always extract to a unique temp path per ClassLoader (prevents reload collision across URLClassLoaders)
        File[] candidateDirs = new File[]{
            new File(System.getProperty("java.io.tmpdir", "/tmp")),
            new File(System.getProperty("user.home", "."), ".cache/mdtx-netopt"),
            new File(System.getProperty("user.dir", "."), ".mdtx-netopt")
        };

        Throwable lastErr = null;
        for(File dir : candidateDirs){
            File tmp = null;
            try{
                if(!dir.exists() && !dir.mkdirs()) continue;
                tmp = File.createTempFile("libmdtx_netopt_", suffix, dir);
                tmp.deleteOnExit();
                try(FileOutputStream out = new FileOutputStream(tmp)){
                    out.write(libBytes);
                }
                System.load(tmp.getAbsolutePath());
                extractedLibFile = tmp;
                return;
            }catch(Throwable t){
                lastErr = t;
                if(tmp != null) tmp.delete();
            }
        }
        throw lastErr != null ? lastErr : new UnsatisfiedLinkError("Failed to extract and load " + resourcePath);
    }

    private static void runCodecSmokeTest(){
        ByteBuffer src = ByteBuffer.allocateDirect(64);
        ByteBuffer cmp = ByteBuffer.allocateDirect(128);
        ByteBuffer dst = ByteBuffer.allocateDirect(64);
        for(int i = 0; i < 64; i++) src.put(i, (byte)(i * 3 + 1));

        // Test LZ4 HC6 roundtrip
        int clen = NativeCodec.lz4CompressDirect(src, 0, 64, cmp, 0, 128, NativeCodec.LZ4_MODE_HC, 6);
        if(clen <= 0) throw new IllegalStateException("LZ4 HC smoke compress failed: " + clen);
        int dlen = NativeCodec.lz4DecompressDirect(cmp, 0, clen, dst, 0, 64);
        if(dlen != 64) throw new IllegalStateException("LZ4 smoke decompress failed: " + dlen);
        for(int i = 0; i < 64; i++){
            if(src.get(i) != dst.get(i)) throw new IllegalStateException("LZ4 smoke mismatch at " + i);
        }
    }

    public static boolean isAvailable(){
        return available;
    }

    public static boolean isCodecEnabled(){
        return available && codecEnabled;
    }

    public static String getUnavailableReason(){
        return unavailableReason;
    }

    public static File getExtractedLibFile(){
        return extractedLibFile;
    }

    public static void recordCodecSuccess(){
        codecConsecutiveFailures.set(0);
    }

    public static void recordCodecFailure(int errCode){
        int count = codecConsecutiveFailures.incrementAndGet();
        if(count >= CIRCUIT_BREAKER_THRESHOLD && codecEnabled){
            codecEnabled = false;
            logWarn("[MDTX-NetOpt] Circuit breaker tripped for native CODEC (last err=" + errCode + "), falling back to pure Java.");
        }
    }

    private static void logInfo(String msg){
        try{
            Log.info(msg);
        }catch(Throwable ignored){
            System.out.println(msg);
        }
    }

    private static void logWarn(String msg){
        try{
            Log.warn(msg);
        }catch(Throwable ignored){
            System.err.println(msg);
        }
    }
}
