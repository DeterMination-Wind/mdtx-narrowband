package mindustryX.nativeaccel;

import java.lang.ref.Cleaner;
import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Native liblz4 (fast & HC) and zlib single-frame whole-block codec JNI bridge.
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
        long handle,
        ByteBuffer src, int srcOff, int srcLen,
        ByteBuffer dst, int dstOff, int dstCap,
        boolean finish);

    public static native long zlibCreateInflater();

    public static native void zlibDestroyInflater(long handle);

    public static native int zlibInflateChunk(
        long handle,
        ByteBuffer src, int srcOff, int srcLen,
        ByteBuffer dst, int dstOff, int dstCap);

    /** Returns a reusable thread-local 64KB DirectByteBuffer for staging heap ByteBuffers. */
    public static ByteBuffer getStagingDirect(){
        ByteBuffer buf = stagingDirect.get();
        buf.clear();
        return buf;
    }

    /** Managed zlib deflater handle with RWLock + reachabilityFence + Cleaner fallback. */
    public static final class ZlibDeflaterHandle implements AutoCloseable{
        private final AtomicLong handleRef;
        private final ReentrantReadWriteLock rwLock;
        private final Cleaner.Cleanable cleanable;

        public ZlibDeflaterHandle(int level){
            long h = zlibCreateDeflater(level);
            if(h == 0) throw new IllegalStateException("Failed to create native zlib deflater");
            this.handleRef = new AtomicLong(h);
            this.rwLock = new ReentrantReadWriteLock();
            final AtomicLong ref = this.handleRef;
            final ReentrantReadWriteLock lock = this.rwLock;
            this.cleanable = NativeAccel.CLEANER.register(this, () -> {
                lock.writeLock().lock();
                try{
                    long ptr = ref.getAndSet(0L);
                    if(ptr != 0L) zlibDestroyDeflater(ptr);
                }finally{
                    lock.writeLock().unlock();
                }
            });
        }

        public long handle(){
            return handleRef.get();
        }

        public int deflate(ByteBuffer src, int srcOff, int srcLen, ByteBuffer dst, int dstOff, int dstCap, boolean finish){
            rwLock.readLock().lock();
            try{
                long h = handleRef.get();
                if(h == 0L) return NativeAccel.MDTX_ERR_STATE;
                return zlibDeflateChunk(h, src, srcOff, srcLen, dst, dstOff, dstCap, finish);
            }finally{
                rwLock.readLock().unlock();
                Reference.reachabilityFence(this);
            }
        }

        @Override
        public void close(){
            cleanable.clean();
        }
    }

    /** Managed zlib inflater handle with RWLock + reachabilityFence + Cleaner fallback. */
    public static final class ZlibInflaterHandle implements AutoCloseable{
        private final AtomicLong handleRef;
        private final ReentrantReadWriteLock rwLock;
        private final Cleaner.Cleanable cleanable;

        public ZlibInflaterHandle(){
            long h = zlibCreateInflater();
            if(h == 0) throw new IllegalStateException("Failed to create native zlib inflater");
            this.handleRef = new AtomicLong(h);
            this.rwLock = new ReentrantReadWriteLock();
            final AtomicLong ref = this.handleRef;
            final ReentrantReadWriteLock lock = this.rwLock;
            this.cleanable = NativeAccel.CLEANER.register(this, () -> {
                lock.writeLock().lock();
                try{
                    long ptr = ref.getAndSet(0L);
                    if(ptr != 0L) zlibDestroyInflater(ptr);
                }finally{
                    lock.writeLock().unlock();
                }
            });
        }

        public long handle(){
            return handleRef.get();
        }

        public int inflate(ByteBuffer src, int srcOff, int srcLen, ByteBuffer dst, int dstOff, int dstCap){
            rwLock.readLock().lock();
            try{
                long h = handleRef.get();
                if(h == 0L) return NativeAccel.MDTX_ERR_STATE;
                return zlibInflateChunk(h, src, srcOff, srcLen, dst, dstOff, dstCap);
            }finally{
                rwLock.readLock().unlock();
                Reference.reachabilityFence(this);
            }
        }

        @Override
        public void close(){
            cleanable.clean();
        }
    }
}
