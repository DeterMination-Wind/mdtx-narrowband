package mindustryX.nativeaccel;

import java.lang.ref.Cleaner;
import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Native per-layer SoA uniform spatial grid physics JNI bridge.
 */
public final class NativePhysics{
    public static final int BYTES_PER_BODY = 17;

    private NativePhysics(){
    }

    public static native long createContext(long seed0, long seed1);

    public static native void destroyContext(long handle);

    public static native int stepLayer(
        long handle, ByteBuffer soaDirectBuf, int count, int capacity,
        float minX, float minY, float worldW, float worldH,
        int iterations, float scl);

    /**
     * Per-layer managed native context + 17B/entity SoA DirectByteBuffer.
     * Protected by ReentrantReadWriteLock + Reference.reachabilityFence against concurrent close/Cleaner UAF.
     */
    public static final class LayerContext implements AutoCloseable{
        private final AtomicLong handleRef;
        private final ReentrantReadWriteLock rwLock;
        private final Cleaner.Cleanable cleanable;

        private int capacity;
        private ByteBuffer soaBuf;
        private FloatBuffer floatView;

        public LayerContext(long seed0, long seed1, int initialCapacity){
            long h = createContext(seed0, seed1);
            if(h == 0L) throw new IllegalStateException("Failed to create native physics context");
            this.handleRef = new AtomicLong(h);
            this.rwLock = new ReentrantReadWriteLock();
            final AtomicLong ref = this.handleRef;
            final ReentrantReadWriteLock lock = this.rwLock;
            this.cleanable = NativeAccel.CLEANER.register(this, () -> {
                lock.writeLock().lock();
                try{
                    long ptr = ref.getAndSet(0L);
                    if(ptr != 0L) destroyContext(ptr);
                }finally{
                    lock.writeLock().unlock();
                }
            });
            allocateSoa(Math.max(16, initialCapacity));
        }

        private void allocateSoa(int newCap){
            // Round up to multiple of 16 for clean 64-byte alignment of SoA planes
            int aligned = (newCap + 15) & ~15;
            ByteBuffer next = ByteBuffer.allocateDirect(aligned * BYTES_PER_BODY).order(ByteOrder.nativeOrder());
            FloatBuffer nextF = next.asFloatBuffer();

            if(this.soaBuf != null && this.capacity > 0){
                int oldCap = this.capacity;
                FloatBuffer oldF = this.floatView;
                for(int i = 0; i < oldCap; i++){
                    nextF.put(i, oldF.get(i));
                    nextF.put(aligned + i, oldF.get(oldCap + i));
                    nextF.put(aligned * 2 + i, oldF.get(oldCap * 2 + i));
                    nextF.put(aligned * 3 + i, oldF.get(oldCap * 3 + i));
                    next.put(aligned * 16 + i, this.soaBuf.get(oldCap * 16 + i));
                }
            }

            this.capacity = aligned;
            this.soaBuf = next;
            this.floatView = nextF;
        }

        public void ensureCapacity(int required){
            if(required > this.capacity){
                int nextCap = Math.max(required, this.capacity * 2);
                allocateSoa(nextCap);
            }
        }

        public int capacity(){
            return capacity;
        }

        public ByteBuffer buffer(){
            return soaBuf;
        }

        public void setBody(int idx, float x, float y, float radius, float mass, boolean local){
            int cap = this.capacity;
            FloatBuffer fb = this.floatView;
            fb.put(idx, x);
            fb.put(cap + idx, y);
            fb.put(cap * 2 + idx, radius);
            fb.put(cap * 3 + idx, mass);
            soaBuf.put(cap * 16 + idx, (byte)(local ? 1 : 0));
        }

        public void setPosAndLocal(int idx, float x, float y, boolean local){
            int cap = this.capacity;
            FloatBuffer fb = this.floatView;
            fb.put(idx, x);
            fb.put(cap + idx, y);
            soaBuf.put(cap * 16 + idx, (byte)(local ? 1 : 0));
        }

        public float getX(int idx){
            return floatView.get(idx);
        }

        public float getY(int idx){
            return floatView.get(capacity + idx);
        }

        public void copyBody(int dstIdx, int srcIdx){
            if(dstIdx == srcIdx) return;
            int cap = this.capacity;
            FloatBuffer fb = this.floatView;
            fb.put(dstIdx, fb.get(srcIdx));
            fb.put(cap + dstIdx, fb.get(cap + srcIdx));
            fb.put(cap * 2 + dstIdx, fb.get(cap * 2 + srcIdx));
            fb.put(cap * 3 + dstIdx, fb.get(cap * 3 + srcIdx));
            soaBuf.put(cap * 16 + dstIdx, soaBuf.get(cap * 16 + srcIdx));
        }

        public int step(int count, float minX, float minY, float worldW, float worldH, int iterations, float scl){
            rwLock.readLock().lock();
            try{
                long h = handleRef.get();
                if(h == 0L) return NativeAccel.MDTX_ERR_STATE;
                return stepLayer(h, soaBuf, count, capacity, minX, minY, worldW, worldH, iterations, scl);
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
