package mindustryX.netopt;

import arc.net.Connection;
import arc.net.FrameworkMessage;
import arc.net.FrameworkMessage.DiscoverHost;
import arc.net.FrameworkMessage.KeepAlive;
import arc.net.FrameworkMessage.Ping;
import arc.net.FrameworkMessage.RegisterTCP;
import arc.net.FrameworkMessage.RegisterUDP;
import arc.net.NetSerializer;
import arc.net.Server;
import arc.util.Log;
import arc.util.Threads;
import arc.util.io.ByteBufferInput;
import arc.util.io.ByteBufferOutput;
import arc.util.io.Reads;
import arc.util.io.Writes;
import mindustry.Vars;
import mindustry.net.ArcNetProvider;
import mindustry.net.Net;
import mindustry.net.Packet;
import mindustry.net.Packets.StreamChunk;
import mindustryX.nativeaccel.NativeAccel;
import mindustryX.nativeaccel.NativeCodec;
import net.jpountz.lz4.LZ4Compressor;
import net.jpountz.lz4.LZ4Exception;
import net.jpountz.lz4.LZ4Factory;
import net.jpountz.lz4.LZ4SafeDecompressor;

import java.lang.reflect.Field;
import java.nio.BufferOverflowException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Hot-swappable ArcNet NetSerializer replacing ArcNetProvider.PacketSerializer at runtime
 * with zero core patches:
 * - C++20 native liblz4 HC Level 6 compression (with automatic compression=0 fallback on incompressible data)
 * - DirectByteBuffer decompressBuffer (zero .array() calls, compatible with Direct & Heap byteBuffers)
 * - Unsigned int length (fixes 32768 short sign bug)
 * - Strict compression==0 bounds checks (BufferUnderflowException / BufferOverflowException)
 * - Pure Java lz4-java graceful fallback
 * - Atomic install() / restore() for clean `sa reload` hot-unloading
 */
public final class NetOptSerializer implements NetSerializer{
    public static final int DEFAULT_HC_LEVEL = 6;

    private static final LZ4SafeDecompressor javaDecompressor = LZ4Factory.fastestInstance().safeDecompressor();
    private static final LZ4Compressor javaCompressor = LZ4Factory.fastestInstance().fastCompressor();

    private final ThreadLocal<ByteBuffer> decompressBuffer = Threads.local(() -> ByteBuffer.allocateDirect(32768));
    private final ThreadLocal<Reads> reads = Threads.local(() -> new Reads(new ByteBufferInput(decompressBuffer.get())));
    private final ThreadLocal<Writes> writes = Threads.local(() -> new Writes(new ByteBufferOutput(decompressBuffer.get())));

    public final AtomicLong nativeCompressedPackets = new AtomicLong();
    public final AtomicLong fallbackUncompressedPackets = new AtomicLong();
    public final AtomicLong javaFallbackPackets = new AtomicLong();

    private volatile boolean active = true;
    private volatile int hcLevel = DEFAULT_HC_LEVEL;

    // Saved reflection targets for atomic restore()
    private Server targetServer;
    private NetSerializer originalSerializer;

    public void setHcLevel(int level){
        this.hcLevel = Math.max(1, Math.min(level, 12));
    }

    public boolean isInstalled(){
        return targetServer != null && originalSerializer != null;
    }

    /** Installs this serializer into Vars.net -> ArcNetProvider -> arc.net.Server (+ udp & active tcp connections). */
    public synchronized boolean install(){
        if(isInstalled()) return true;
        if(Vars.net == null) return false;
        try{
            Field providerField = Net.class.getDeclaredField("provider");
            providerField.setAccessible(true);
            Object provider = providerField.get(Vars.net);
            if(!(provider instanceof ArcNetProvider)) return false;

            Field serverField = ArcNetProvider.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Server srv = (Server)serverField.get(provider);
            if(srv == null) return false;

            Field serField = Server.class.getDeclaredField("serializer");
            serField.setAccessible(true);
            NetSerializer orig = (NetSerializer)serField.get(srv);
            if(orig == null || orig == this) return false;

            this.targetServer = srv;
            this.originalSerializer = orig;
            this.active = true;

            applySerializerToServer(srv, this);
            return true;
        }catch(Throwable t){
            Log.warn("[MDTX-NetOpt] Could not hook ArcNetProvider serializer (continuing with existing serializer): @", t.getMessage());
            this.targetServer = null;
            this.originalSerializer = null;
            return false;
        }
    }

    /** Atomically restores the original ArcNetProvider.PacketSerializer on plugin disable/reload. */
    public synchronized boolean restore(){
        this.active = false;
        Server srv = this.targetServer;
        NetSerializer orig = this.originalSerializer;
        this.targetServer = null;
        this.originalSerializer = null;
        if(srv == null || orig == null) return false;
        try{
            applySerializerToServer(srv, orig);
            return true;
        }catch(Throwable t){
            Log.err("[MDTX-NetOpt] Failed to restore original ArcNet serializer", t);
            return false;
        }
    }

    /** Directly installs into a given arc.net.Server instance (also used by HotReloadTest). */
    public synchronized boolean installOnServer(Server srv){
        if(srv == null) return false;
        try{
            Field serField = Server.class.getDeclaredField("serializer");
            serField.setAccessible(true);
            NetSerializer orig = (NetSerializer)serField.get(srv);
            if(orig == null || orig == this) return false;
            this.targetServer = srv;
            this.originalSerializer = orig;
            this.active = true;
            applySerializerToServer(srv, this);
            return true;
        }catch(Throwable t){
            return false;
        }
    }

    private static void applySerializerToServer(Server srv, NetSerializer ser) throws Exception{
        Field serField = Server.class.getDeclaredField("serializer");
        serField.setAccessible(true);
        serField.set(srv, ser);

        // Also update Server.udp.serialization if bound
        Field udpField = Server.class.getDeclaredField("udp");
        udpField.setAccessible(true);
        Object udp = udpField.get(srv);
        if(udp != null){
            Field udpSer = udp.getClass().getDeclaredField("serialization");
            udpSer.setAccessible(true);
            udpSer.set(udp, ser);
        }

        // Also update active Connection.tcp.serialization so already-connected clients immediately switch
        Field connsField = Server.class.getDeclaredField("connections");
        connsField.setAccessible(true);
        Connection[] conns = (Connection[])connsField.get(srv);
        if(conns != null){
            Field tcpField = Connection.class.getDeclaredField("tcp");
            tcpField.setAccessible(true);
            for(Connection c : conns){
                if(c == null) continue;
                Object tcp = tcpField.get(c);
                if(tcp != null){
                    Field tcpSer = tcp.getClass().getDeclaredField("serialization");
                    tcpSer.setAccessible(true);
                    tcpSer.set(tcp, ser);
                }
            }
        }
    }

    @Override
    public Object read(ByteBuffer byteBuffer){
        if(byteBuffer.limit() == 0) return null;

        byte id = byteBuffer.get();
        if(id == -2){
            return readFramework(byteBuffer);
        }

        Packet packet = Net.newPacket(id);
        if(Vars.net != null && !packet.allow(Vars.net.server() && !Net.fakeServer)){
            throw new RuntimeException("Invalid packet type for endpoint: " + packet.getClass());
        }
        ByteBuffer buffer = decompressBuffer.get();
        int length = byteBuffer.getShort() & 0xffff;
        byte compression = byteBuffer.get();

        if(compression == 0){
            if(length > byteBuffer.remaining()) throw new BufferUnderflowException();
            if(length > buffer.capacity()) throw new BufferOverflowException();
            int startPos = byteBuffer.position();
            ByteBuffer dup = byteBuffer.duplicate();
            dup.limit(startPos + length);
            buffer.clear();
            buffer.put(dup);
            buffer.flip();
            packet.read(reads.get(), length);
            byteBuffer.position(startPos + buffer.position());
        }else{
            int compressedLength = byteBuffer.limit() - byteBuffer.position();
            int startPos = byteBuffer.position();
            boolean usedNative = false;
            if(active && NativeAccel.isCodecEnabled() && length <= buffer.capacity()){
                int res;
                if(byteBuffer.isDirect()){
                    res = NativeCodec.lz4DecompressDirect(byteBuffer, startPos, compressedLength, buffer, 0, length);
                }else if(compressedLength <= NativeCodec.STAGING_DIRECT_CAPACITY){
                    ByteBuffer staging = NativeCodec.getStagingDirect();
                    ByteBuffer dup = byteBuffer.duplicate();
                    dup.limit(startPos + compressedLength);
                    staging.put(dup);
                    res = NativeCodec.lz4DecompressDirect(staging, 0, compressedLength, buffer, 0, length);
                }else{
                    res = Integer.MIN_VALUE;
                }
                if(res >= 0){
                    NativeAccel.recordCodecSuccess();
                    usedNative = true;
                }else if(res == NativeAccel.MDTX_ERR_CODEC){
                    throw new LZ4Exception("Native LZ4 decompression failed");
                }else if(res != Integer.MIN_VALUE){
                    NativeAccel.recordCodecFailure(res);
                }
            }
            if(!usedNative){
                javaDecompressor.decompress(byteBuffer, startPos, compressedLength, buffer, 0, length);
            }
            buffer.position(0);
            buffer.limit(length);
            packet.read(reads.get(), length);
            byteBuffer.position(startPos + compressedLength);
        }

        return packet;
    }

    @Override
    public void write(ByteBuffer byteBuffer, Object o){
        if(o instanceof ByteBuffer raw){
            byteBuffer.put(raw);
        }else if(o instanceof FrameworkMessage msg){
            byteBuffer.put((byte)-2);
            writeFramework(byteBuffer, msg);
        }else{
            if(!(o instanceof Packet pack)) throw new RuntimeException("All sent objects must extend Packet! Class: " + o.getClass());
            byte id = Net.getPacketId(pack);
            byteBuffer.put(id);

            ByteBuffer temp = decompressBuffer.get();
            temp.position(0);
            temp.limit(temp.capacity());
            pack.write(writes.get());

            // Unsigned int length (fixes 32768 short sign overflow bug)
            int uncompressedLen = temp.position();
            byteBuffer.putShort((short)uncompressedLen);

            if(uncompressedLen < 36 || pack instanceof StreamChunk){
                byteBuffer.put((byte)0);
                temp.flip();
                byteBuffer.put(temp);
                return;
            }

            int flagPos = byteBuffer.position();
            byteBuffer.put((byte)1);
            int dstPos = byteBuffer.position();
            int dstRem = byteBuffer.remaining();

            int written = -1;
            if(active && NativeAccel.isCodecEnabled()){
                int res;
                if(byteBuffer.isDirect()){
                    res = NativeCodec.lz4CompressDirect(temp, 0, uncompressedLen, byteBuffer, dstPos, dstRem, NativeCodec.LZ4_MODE_HC, hcLevel);
                    if(res > 0 && res < uncompressedLen){
                        NativeAccel.recordCodecSuccess();
                        nativeCompressedPackets.incrementAndGet();
                        byteBuffer.position(dstPos + res);
                        return;
                    }else if(res > 0 || res == NativeAccel.MDTX_ERR_BUF){
                        // Incompressible packet: fall back to compression=0 raw so wire size never inflates
                        if(uncompressedLen <= dstRem){
                            byteBuffer.put(flagPos, (byte)0);
                            temp.flip();
                            byteBuffer.put(temp);
                            fallbackUncompressedPackets.incrementAndGet();
                            return;
                        }
                    }else{
                        NativeAccel.recordCodecFailure(res);
                    }
                }else if(uncompressedLen <= 32768){
                    ByteBuffer staging = NativeCodec.getStagingDirect();
                    int stageCap = Math.min(dstRem, staging.capacity());
                    res = NativeCodec.lz4CompressDirect(temp, 0, uncompressedLen, staging, 0, stageCap, NativeCodec.LZ4_MODE_HC, hcLevel);
                    if(res > 0 && res < uncompressedLen){
                        NativeAccel.recordCodecSuccess();
                        nativeCompressedPackets.incrementAndGet();
                        staging.position(0).limit(res);
                        byteBuffer.put(staging);
                        return;
                    }else if(res > 0 || res == NativeAccel.MDTX_ERR_BUF){
                        if(uncompressedLen <= dstRem){
                            byteBuffer.put(flagPos, (byte)0);
                            temp.flip();
                            byteBuffer.put(temp);
                            fallbackUncompressedPackets.incrementAndGet();
                            return;
                        }
                    }else{
                        NativeAccel.recordCodecFailure(res);
                    }
                }
            }

            // Pure Java lz4-java fallback
            javaFallbackPackets.incrementAndGet();
            written = javaCompressor.compress(temp, 0, uncompressedLen, byteBuffer, dstPos, dstRem);
            if(written >= uncompressedLen && uncompressedLen <= dstRem){
                byteBuffer.put(flagPos, (byte)0);
                temp.flip();
                byteBuffer.put(temp);
                fallbackUncompressedPackets.incrementAndGet();
            }else{
                byteBuffer.position(dstPos + written);
            }
        }
    }

    private void writeFramework(ByteBuffer buffer, FrameworkMessage message){
        if(message instanceof Ping p){
            buffer.put((byte)0);
            buffer.putInt(p.id);
            buffer.put(p.isReply ? (byte)1 : (byte)0);
        }else if(message instanceof DiscoverHost){
            buffer.put((byte)1);
        }else if(message instanceof KeepAlive){
            buffer.put((byte)2);
        }else if(message instanceof RegisterUDP p){
            buffer.put((byte)3);
            buffer.putInt(p.connectionID);
        }else if(message instanceof RegisterTCP p){
            buffer.put((byte)4);
            buffer.putInt(p.connectionID);
        }
    }

    private FrameworkMessage readFramework(ByteBuffer buffer){
        byte id = buffer.get();
        if(id == 0){
            Ping p = new Ping();
            p.id = buffer.getInt();
            p.isReply = buffer.get() == 1;
            return p;
        }else if(id == 1){
            return FrameworkMessage.discoverHost;
        }else if(id == 2){
            return FrameworkMessage.keepAlive;
        }else if(id == 3){
            RegisterUDP p = new RegisterUDP();
            p.connectionID = buffer.getInt();
            return p;
        }else if(id == 4){
            RegisterTCP p = new RegisterTCP();
            p.connectionID = buffer.getInt();
            return p;
        }else{
            throw new RuntimeException("Unknown framework message!");
        }
    }
}
