package mindustryX.nativeaccel;

import java.lang.ref.Cleaner;
import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Native per-flowfield divisionless BFS pathfinder JNI bridge.
 */
public final class NativePathfinder{
    public static final int STATUS_COMPLETE = 0;
    public static final int STATUS_PARTIAL  = 1;
    public static final int STATUS_IDLE     = 2;
    public static final int STATUS_OVERFLOW = 3;

    private NativePathfinder(){
    }

    public static native long createFlowfield(int w, int h);

    public static native void destroyFlowfield(long handle);

    public static native int pushTargets(
        long handle, ByteBuffer weightsBuf, ByteBuffer searchesBuf,
        int[] targets, int targetCount, int w, int h,
        short searchId, boolean fillImpassable, boolean resetSearches);

    public static native int stepFrontier(
        long handle, ByteBuffer tilesBuf, ByteBuffer weightsBuf, ByteBuffer searchesBuf,
        int w, int h, int teamId, int costTypeId, short searchId, long nsToRun);

    /**
     * Per-Flowfield managed native ring queue + off-heap weights/searches buffers.
     * Protected by ReentrantReadWriteLock + Reference.reachabilityFence against concurrent close/Cleaner UAF.
     */
    public static final class FlowfieldContext implements AutoCloseable{
        private final AtomicLong handleRef;
        private final ReentrantReadWriteLock rwLock;
        private final Cleaner.Cleanable cleanable;

        public final int width;
        public final int height;
        public final ByteBuffer weightsBuf;
        public final IntBuffer weightsInt;
        public final ByteBuffer searchesBuf;
        public final ShortBuffer searchesShort;

        public FlowfieldContext(int w, int h){
            long handle = createFlowfield(w, h);
            if(handle == 0L) throw new IllegalStateException("Failed to create native flowfield (" + w + "x" + h + ")");
            this.handleRef = new AtomicLong(handle);
            this.rwLock = new ReentrantReadWriteLock();
            final AtomicLong ref = this.handleRef;
            final ReentrantReadWriteLock lock = this.rwLock;
            this.cleanable = NativeAccel.CLEANER.register(this, () -> {
                lock.writeLock().lock();
                try{
                    long ptr = ref.getAndSet(0L);
                    if(ptr != 0L) destroyFlowfield(ptr);
                }finally{
                    lock.writeLock().unlock();
                }
            });

            this.width = w;
            this.height = h;
            int total = w * h;
            this.weightsBuf = ByteBuffer.allocateDirect(total * 4).order(ByteOrder.nativeOrder());
            this.weightsInt = this.weightsBuf.asIntBuffer();
            this.searchesBuf = ByteBuffer.allocateDirect(total * 2).order(ByteOrder.nativeOrder());
            this.searchesShort = this.searchesBuf.asShortBuffer();
        }

        public int pushTargets(int[] targets, int targetCount, short searchId, boolean fillImpassable, boolean resetSearches){
            rwLock.readLock().lock();
            try{
                long h = handleRef.get();
                if(h == 0L) return NativeAccel.MDTX_ERR_STATE;
                return NativePathfinder.pushTargets(h, weightsBuf, searchesBuf, targets, targetCount, width, height, searchId, fillImpassable, resetSearches);
            }finally{
                rwLock.readLock().unlock();
                Reference.reachabilityFence(this);
            }
        }

        public int stepFrontier(ByteBuffer tilesBuf, int teamId, int costTypeId, short searchId, long nsToRun){
            rwLock.readLock().lock();
            try{
                long h = handleRef.get();
                if(h == 0L) return NativeAccel.MDTX_ERR_STATE;
                return NativePathfinder.stepFrontier(h, tilesBuf, weightsBuf, searchesBuf, width, height, teamId, costTypeId, searchId, nsToRun);
            }finally{
                rwLock.readLock().unlock();
                Reference.reachabilityFence(this);
            }
        }

        public void copyWeightsTo(int[] dst){
            try{
                IntBuffer view = weightsInt.duplicate();
                view.clear();
                view.get(dst, 0, Math.min(dst.length, width * height));
            }finally{
                Reference.reachabilityFence(this);
            }
        }

        @Override
        public void close(){
            cleanable.clean();
        }
    }
}
