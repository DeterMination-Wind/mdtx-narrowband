package mindustryX.nativeaccel;

import arc.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.lang.ref.Cleaner;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lifecycle, ABI handshake, smoke self-test, feature flags, and runtime circuit breaker
 * for MindustryX C++20 JNI native acceleration (libmdtx_native.so).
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
    private static volatile boolean physicsEnabled = false;
    private static volatile boolean pathfinderEnabled = false;

    private static volatile int lz4HcThreshold = -1;
    private static volatile int lz4HcLevel = 6;

    private static final AtomicInteger codecConsecutiveFailures = new AtomicInteger(0);
    private static final AtomicInteger physicsConsecutiveFailures = new AtomicInteger(0);
    private static final AtomicInteger pathfinderConsecutiveFailures = new AtomicInteger(0);

    private static volatile String unavailableReason = null;

    static{
        init();
    }

    private NativeAccel(){
    }

    public static native int nativeGetAbiVersion();

    public static synchronized void init(){
        if(initialized) return;
        initialized = true;

        boolean globalEnabled = parseBoolProp("mdtx.native.enabled", true);
        String envEnabled = System.getenv("MDTX_NATIVE_ENABLED");
        if(envEnabled != null && (envEnabled.equals("0") || envEnabled.equalsIgnoreCase("false"))){
            globalEnabled = false;
        }

        if(!globalEnabled){
            unavailableReason = "disabled by configuration";
            logInfo("[MDTX-Native] Native acceleration disabled via configuration.");
            return;
        }

        lz4HcThreshold = parseIntProp("mdtx.native.lz4.hcThreshold", -1);
        lz4HcLevel = parseIntProp("mdtx.native.lz4.hcLevel", 6);

        try{
            loadLibrary();
            int abi = nativeGetAbiVersion();
            if(abi != EXPECTED_ABI_VERSION){
                throw new IllegalStateException("ABI version mismatch: expected " + EXPECTED_ABI_VERSION + ", got " + abi);
            }
            runSmokeTest();

            available = true;
            codecEnabled = parseBoolProp("mdtx.native.codec", true);
            physicsEnabled = parseBoolProp("mdtx.native.physics", true);
            pathfinderEnabled = parseBoolProp("mdtx.native.pathfinder", true);
            logInfo("[MDTX-Native] Native acceleration active (ABI=" + abi
                + ", codec=" + codecEnabled
                + ", physics=" + physicsEnabled
                + ", pathfinder=" + pathfinderEnabled + ").");
        }catch(Throwable t){
            available = false;
            codecEnabled = false;
            physicsEnabled = false;
            pathfinderEnabled = false;
            unavailableReason = t.getClass().getSimpleName() + ": " + t.getMessage();
            logWarn("[MDTX-Native] Native acceleration unavailable (" + unavailableReason + "), falling back to pure Java.");
        }
    }

    private static boolean isAndroid(){
        String vm = System.getProperty("java.vm.name", "").toLowerCase(Locale.ROOT);
        String vendor = System.getProperty("java.vendor", "").toLowerCase(Locale.ROOT);
        String runtime = System.getProperty("java.runtime.name", "").toLowerCase(Locale.ROOT);
        return vm.contains("dalvik") || vm.contains("art") || vendor.contains("android") || runtime.contains("android");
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

    private static void loadLibrary() throws Throwable{
        String explicitPath = System.getProperty("mdtx.native.path");
        if(explicitPath != null && !explicitPath.isEmpty()){
            System.load(explicitPath);
            return;
        }

        // On Android, APK bundles lib/<abi>/libmdtx_native.so directly; never extract to temp files.
        if(isAndroid()){
            System.loadLibrary("mdtx_native");
            return;
        }

        Throwable lastError = null;
        try{
            System.loadLibrary("mdtx_native");
            return;
        }catch(Throwable t){
            lastError = t;
        }

        String os = detectOs();
        String arch = detectArch();
        String suffix = detectLibSuffix(os);
        String resourcePath = detectResourcePath(os, arch);

        byte[] libBytes;
        try(InputStream in = NativeAccel.class.getResourceAsStream(resourcePath)){
            if(in == null){
                throw lastError != null ? lastError : new UnsatisfiedLinkError("Native resource not found: " + resourcePath);
            }
            libBytes = in.readAllBytes();
        }

        // Try multiple temp directories to handle Linux servers where /tmp is mounted noexec
        File[] candidateDirs = new File[]{
            new File(System.getProperty("java.io.tmpdir", "/tmp")),
            new File(System.getProperty("user.home", "."), ".cache/mdtx-native"),
            new File(System.getProperty("user.dir", "."), ".mdtx-native")
        };

        Throwable extractErr = lastError;
        for(File dir : candidateDirs){
            File tmp = null;
            try{
                if(!dir.exists() && !dir.mkdirs()) continue;
                tmp = File.createTempFile("mdtx_native_", suffix, dir);
                tmp.deleteOnExit();
                try(FileOutputStream out = new FileOutputStream(tmp)){
                    out.write(libBytes);
                }
                System.load(tmp.getAbsolutePath());
                return;
            }catch(Throwable t){
                extractErr = t;
                if(tmp != null) tmp.delete();
            }
        }
        throw extractErr != null ? extractErr : new UnsatisfiedLinkError("Failed to extract and load " + resourcePath);
    }

    private static void runSmokeTest(){
        // 1. LZ4 64B roundtrip
        ByteBuffer src = ByteBuffer.allocateDirect(64);
        ByteBuffer cmp = ByteBuffer.allocateDirect(128);
        ByteBuffer dst = ByteBuffer.allocateDirect(64);
        for(int i = 0; i < 64; i++) src.put(i, (byte)(i * 3 + 1));
        int clen = NativeCodec.lz4CompressDirect(src, 0, 64, cmp, 0, 128, 0, 1);
        if(clen <= 0) throw new IllegalStateException("LZ4 smoke compress failed: " + clen);
        int dlen = NativeCodec.lz4DecompressDirect(cmp, 0, clen, dst, 0, 64);
        if(dlen != 64) throw new IllegalStateException("LZ4 smoke decompress failed: " + dlen);
        for(int i = 0; i < 64; i++){
            if(src.get(i) != dst.get(i)) throw new IllegalStateException("LZ4 smoke mismatch at byte " + i);
        }

        // 2. Zlib 64B roundtrip
        long def = NativeCodec.zlibCreateDeflater(1);
        long inf = NativeCodec.zlibCreateInflater();
        if(def == 0 || inf == 0){
            if(def != 0) NativeCodec.zlibDestroyDeflater(def);
            if(inf != 0) NativeCodec.zlibDestroyInflater(inf);
            throw new IllegalStateException("zlib smoke create failed");
        }
        try{
            int zlen = NativeCodec.zlibDeflateChunk(def, src, 0, 64, cmp, 0, 128, true);
            if(zlen <= 0) throw new IllegalStateException("zlib smoke deflate failed: " + zlen);
            int ulen = NativeCodec.zlibInflateChunk(inf, cmp, 0, zlen, dst, 0, 64);
            if(ulen != 64) throw new IllegalStateException("zlib smoke inflate failed: " + ulen);
            for(int i = 0; i < 64; i++){
                if(src.get(i) != dst.get(i)) throw new IllegalStateException("zlib smoke mismatch at byte " + i);
            }
        }finally{
            NativeCodec.zlibDestroyDeflater(def);
            NativeCodec.zlibDestroyInflater(inf);
        }

        // 3. Physics 2-unit collision step
        long pctx = NativePhysics.createContext(1L, 2L);
        if(pctx == 0) throw new IllegalStateException("physics smoke create failed");
        try{
            ByteBuffer soa = ByteBuffer.allocateDirect(4 * 17).order(ByteOrder.nativeOrder());
            FloatBuffer fb = soa.asFloatBuffer();
            fb.put(0, 10f); fb.put(1, 14f); // x
            fb.put(4, 10f); fb.put(5, 10f); // y
            fb.put(8, 5f);  fb.put(9, 5f);  // r
            fb.put(12, 1f); fb.put(13, 1f); // m
            soa.put(4 * 16, (byte)1);
            soa.put(4 * 16 + 1, (byte)1);
            int pairs = NativePhysics.stepLayer(pctx, soa, 2, 4, 0f, 0f, 100f, 100f, 1, 1.25f);
            if(pairs != 1) throw new IllegalStateException("physics smoke step failed: " + pairs);
        }finally{
            NativePhysics.destroyContext(pctx);
        }

        // 4. Pathfinder 4x4 flowfield
        long ff = NativePathfinder.createFlowfield(4, 4);
        if(ff == 0) throw new IllegalStateException("pathfinder smoke create failed");
        try{
            ByteBuffer tiles = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder());
            ByteBuffer weights = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder());
            ByteBuffer searches = ByteBuffer.allocateDirect(16 * 2).order(ByteOrder.nativeOrder());
            int pushed = NativePathfinder.pushTargets(ff, weights, searches, new int[]{0}, 1, 4, 4, (short)1, true, true);
            if(pushed != 1) throw new IllegalStateException("pathfinder smoke push failed: " + pushed);
            int status = NativePathfinder.stepFrontier(ff, tiles, weights, searches, 4, 4, 1, 4, (short)1, -1L);
            if(status != NativePathfinder.STATUS_COMPLETE) throw new IllegalStateException("pathfinder smoke step failed: " + status);
            IntBuffer wi = weights.asIntBuffer();
            if(wi.get(0) != 0 || wi.get(15) != 6) throw new IllegalStateException("pathfinder smoke weight mismatch: " + wi.get(15));
        }finally{
            NativePathfinder.destroyFlowfield(ff);
        }
    }

    public static boolean isAvailable(){
        return available;
    }

    public static boolean isCodecEnabled(){
        return available && codecEnabled;
    }

    public static boolean isPhysicsEnabled(){
        return available && physicsEnabled;
    }

    public static boolean isPathfinderEnabled(){
        return available && pathfinderEnabled;
    }

    public static int getLz4HcThreshold(){
        return lz4HcThreshold;
    }

    public static int getLz4HcLevel(){
        return lz4HcLevel;
    }

    public static String getUnavailableReason(){
        return unavailableReason;
    }

    public static void recordCodecSuccess(){
        codecConsecutiveFailures.set(0);
    }

    public static void recordCodecFailure(int errCode){
        int count = codecConsecutiveFailures.incrementAndGet();
        if(count >= CIRCUIT_BREAKER_THRESHOLD && codecEnabled){
            codecEnabled = false;
            logWarn("[MDTX-Native] Circuit breaker tripped for CODEC after " + count + " consecutive failures (last err=" + errCode + "). Falling back to pure Java.");
        }
    }

    public static void recordPhysicsSuccess(){
        physicsConsecutiveFailures.set(0);
    }

    public static void recordPhysicsFailure(int errCode){
        int count = physicsConsecutiveFailures.incrementAndGet();
        if(count >= CIRCUIT_BREAKER_THRESHOLD && physicsEnabled){
            physicsEnabled = false;
            logWarn("[MDTX-Native] Circuit breaker tripped for PHYSICS after " + count + " consecutive failures (last err=" + errCode + "). Falling back to pure Java.");
        }
    }

    public static void recordPathfinderSuccess(){
        pathfinderConsecutiveFailures.set(0);
    }

    public static void recordPathfinderFailure(int errCode){
        int count = pathfinderConsecutiveFailures.incrementAndGet();
        if(count >= CIRCUIT_BREAKER_THRESHOLD && pathfinderEnabled){
            pathfinderEnabled = false;
            logWarn("[MDTX-Native] Circuit breaker tripped for PATHFINDER after " + count + " consecutive failures (last err=" + errCode + "). Falling back to pure Java.");
        }
    }

    private static boolean parseBoolProp(String key, boolean defaultVal){
        String v = System.getProperty(key);
        if(v == null) return defaultVal;
        return !v.equalsIgnoreCase("false") && !v.equals("0");
    }

    private static int parseIntProp(String key, int defaultVal){
        String v = System.getProperty(key);
        if(v == null) return defaultVal;
        try{
            return Integer.parseInt(v.trim());
        }catch(NumberFormatException ignored){
            return defaultVal;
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
