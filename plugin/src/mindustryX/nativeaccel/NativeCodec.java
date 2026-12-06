package mindustryX.nativeaccel;

import java.nio.ByteBuffer;

/**
 * Native liblz4 (fast & HC) and zlib JNI bridge declarations matching libmdtx_native.so exports.
 */
public final class NativeCodec{
    public static final int LZ4_MODE_FAST = 0;
    public static final int LZ4_MODE_HC   = 1;

    public static final int STAGING_DIRECT_CAPACITY = 65536;

    private static final ThreadLocal<ByteBuffer> stagingDirect =
        ThreadLocal.withInitial(() -> ByteBuffer.allocateDirect(STAGING_DIRECT_CAPACITY));

    private NativeCodec(){
    }

    public static native int lz4CompressDirect(
        ByteBuffer src, int srcOff, int srcLen,
        ByteBuffer dst, int dstOff, int dstCap,
        int mode, int level);

    public static native int lz4DecompressDirect(
        ByteBuffer src, int srcOff, int srcLen,
        ByteBuffer dst, int dstOff, int expectedUncompressedLen);

    public static native long zlibCreateDeflater(int level);
    public static native void zlibDestroyDeflater(long handle);
    public static native int zlibDeflateChunk(
        long handle, ByteBuffer src, int srcOff, int srcLen,
        ByteBuffer dst, int dstOff, int dstCap, boolean finish);

    public static native long zlibCreateInflater();
    public static native void zlibDestroyInflater(long handle);
    public static native int zlibInflateChunk(
        long handle, ByteBuffer src, int srcOff, int srcLen,
        ByteBuffer dst, int dstOff, int dstCap);

    public static ByteBuffer getStagingDirect(){
        ByteBuffer buf = stagingDirect.get();
        buf.clear();
        return buf;
    }

    public static void clearThreadLocal(){
        stagingDirect.remove();
    }
}
