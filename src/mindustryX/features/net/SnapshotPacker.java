package mindustryX.features.net;

import arc.func.*;
import arc.util.io.*;
import net.jpountz.lz4.*;

/**
 * Pre-check + dual-threshold dynamic LZ4-budgeted snapshot packer.
 * Ensures every packed UDP snapshot stays strictly within 1-MTU ({@code maxUdpPayload})
 * while allowing single oversized entities (when {@code count == 0}) to be emitted alone.
 */
public class SnapshotPacker{
    /** 4B PacketSerializer outer header + 2B amount + 2B byte[] length inner header. */
    private static final int HEADER_OVERHEAD = 8;
    private static final LZ4Compressor fastCompressor = LZ4Factory.fastestInstance().fastCompressor();

    private final ReusableByteOutStream out = new ReusableByteOutStream(4096);
    private byte[] probeSrc = new byte[4096];
    private byte[] probeDst = new byte[fastCompressor.maxCompressedLength(4096)];

    private int count = 0;
    private int maxUdpPayload = 1280;
    private int maxUncompressed = 2048;
    private int maxEntries = 0;
    private boolean dynamicMtuCheck = true;
    private Cons2<Short, byte[]> flushCallback;

    public void begin(int maxUdpPayload, int maxUncompressed, int maxEntries, boolean dynamicMtuCheck, Cons2<Short, byte[]> flushCallback){
        this.maxUdpPayload = maxUdpPayload;
        this.maxUncompressed = maxUncompressed;
        this.maxEntries = maxEntries;
        this.dynamicMtuCheck = dynamicMtuCheck;
        this.flushCallback = flushCallback;
        this.out.reset();
        this.count = 0;
    }

    public void append(byte[] src, int off, int len){
        if(count > 0){
            if((maxEntries > 0 && count >= maxEntries) || count >= Short.MAX_VALUE){
                flush();
            }else{
                int curSize = out.size();
                int candidateLen = curSize + len;
                if(candidateLen > maxUncompressed){
                    flush();
                }else if(dynamicMtuCheck && candidateLen + HEADER_OVERHEAD > maxUdpPayload){
                    // Candidate exceeds raw MTU budget; probe compressed size using fastCompressor.
                    ensureProbeCapacity(candidateLen);
                    System.arraycopy(out.getBytes(), 0, probeSrc, 0, curSize);
                    System.arraycopy(src, off, probeSrc, curSize, len);
                    int estCompressed = fastCompressor.compress(probeSrc, 0, candidateLen, probeDst, 0, probeDst.length);
                    if(estCompressed + HEADER_OVERHEAD > maxUdpPayload){
                        flush();
                    }
                }
            }
        }

        // Fast path or post-flush append (single oversized entry when count == 0 is allowed alone).
        out.write(src, off, len);
        count++;
    }

    public void flush(){
        if(count > 0){
            short sent = (short)count;
            byte[] payload = out.toByteArray();
            out.reset();
            count = 0;
            if(flushCallback != null){
                flushCallback.get(sent, payload);
            }
        }
    }

    public int count(){
        return count;
    }

    private void ensureProbeCapacity(int candidateLen){
        if(probeSrc.length < candidateLen){
            int newSize = Math.max(candidateLen, probeSrc.length * 2);
            probeSrc = new byte[newSize];
        }
        int neededDst = fastCompressor.maxCompressedLength(candidateLen);
        if(probeDst.length < neededDst){
            probeDst = new byte[Math.max(neededDst, probeDst.length * 2)];
        }
    }

    /** 64-bit FNV-1a hash over a byte slice. */
    public static long fnv1a64(byte[] data, int off, int len){
        long h = 0xcbf29ce484222325L;
        for(int i = off, end = off + len; i < end; i++){
            h ^= (data[i] & 0xffL);
            h *= 0x100000001b3L;
        }
        return h;
    }

    /** Mixes a 64-bit value into an ongoing FNV-1a 64-bit hash. */
    public static long mix64(long hash, long value){
        hash ^= (value & 0xffL); hash *= 0x100000001b3L;
        hash ^= ((value >>> 8) & 0xffL); hash *= 0x100000001b3L;
        hash ^= ((value >>> 16) & 0xffL); hash *= 0x100000001b3L;
        hash ^= ((value >>> 24) & 0xffL); hash *= 0x100000001b3L;
        hash ^= ((value >>> 32) & 0xffL); hash *= 0x100000001b3L;
        hash ^= ((value >>> 40) & 0xffL); hash *= 0x100000001b3L;
        hash ^= ((value >>> 48) & 0xffL); hash *= 0x100000001b3L;
        hash ^= ((value >>> 56) & 0xffL); hash *= 0x100000001b3L;
        return hash;
    }

    /** Mixes a 32-bit int into an ongoing FNV-1a 64-bit hash. */
    public static long mix32(long hash, int value){
        hash ^= (value & 0xffL); hash *= 0x100000001b3L;
        hash ^= ((value >>> 8) & 0xffL); hash *= 0x100000001b3L;
        hash ^= ((value >>> 16) & 0xffL); hash *= 0x100000001b3L;
        hash ^= ((value >>> 24) & 0xffL); hash *= 0x100000001b3L;
        return hash;
    }
}
