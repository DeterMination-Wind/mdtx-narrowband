package mindustryX.features.net;

import arc.struct.*;
import arc.util.*;
import arc.util.io.*;
import mindustry.gen.*;
import mindustry.world.blocks.power.*;
import mindustry.world.blocks.production.*;
import mindustry.world.meta.*;

import java.io.*;

import static mindustry.Vars.*;

/**
 * Optimizes {@code blockSnapshot} (L3b + S3) and {@code buildHealthUpdate} (L6):
 * <ul>
 *   <li>Splits the 6s full-map block snapshot burst into 30 strictly anchored 200ms slices.</li>
 *   <li>64-bit FNV-1a hash dirty detection with 60s (10 full cycles) round-robin fallback refresh.</li>
 *   <li>Caps each packet to at most 24 buildings and 1-MTU via {@link SnapshotPacker}.</li>
 *   <li>Optional 12s slow tier for pure production blocks ({@link GenericCrafter}, {@link PowerGenerator}, {@link Separator}).</li>
 *   <li>Net-change filtering for {@code buildHealthUpdate} keyed by {@code (pos, buildId)}.</li>
 * </ul>
 */
public class BlockSyncOptimizer{
    private static final int TOTAL_SLICES = 30;
    private static final int MAX_BLOCKS_PER_PACKET = 24;

    private final Timekeeper sliceTimer = Timekeeper.ofSeconds(0.2f);
    private final Seq<Building> snapshotQueue = new Seq<>(false, 256);
    private final IntMap<BlockCacheEntry> blockCache = new IntMap<>();
    private final IntMap<HealthCacheEntry> lastSyncedHealth = new IntMap<>();
    private final IntSeq staleKeys = new IntSeq(false, 64);

    private final ReusableByteOutStream itemStream = new ReusableByteOutStream(256);
    private final DataOutputStream itemData = new DataOutputStream(itemStream);
    private final Writes itemWrites = new Writes(itemData);
    private final SnapshotPacker packer = new SnapshotPacker();

    private int sliceInCycle = 0;
    private int queueIndex = 0;
    private int fullCycleCount = 0;

    private static final class BlockCacheEntry{
        int buildId;
        long lastHash64;
        int lastSentCycle;
        int lastForcedCycle;
    }

    private static final class HealthCacheEntry{
        int buildId;
        float health;
    }

    public void stepBlockSync() throws IOException{
        if(!sliceTimer.poll()) return;

        if(sliceInCycle == 0){
            snapshotQueue.clear();
            for(var team : state.teams.present){
                for(var build : indexer.getFlagged(team.team, BlockFlag.synced)){
                    snapshotQueue.add(build);
                }
            }
            queueIndex = 0;
            fullCycleCount++;

            if(fullCycleCount % 10 == 0){
                pruneStaleCache();
            }
        }

        sliceInCycle = (sliceInCycle + 1) % TOTAL_SLICES;

        if(snapshotQueue.isEmpty() || queueIndex >= snapshotQueue.size) return;

        int sliceCount = Math.max(1, (snapshotQueue.size + TOTAL_SLICES - 1) / TOTAL_SLICES);
        int end = Math.min(snapshotQueue.size, queueIndex + sliceCount);
        int fullRefreshCycles = BandwidthConfig.getBlockFullRefreshCycles();
        boolean slowProd = BandwidthConfig.isBlockProductionSlowTier();

        packer.begin(
            BandwidthConfig.getSnapshotMaxUdpPayload(),
            BandwidthConfig.getSnapshotMaxUncompressedSize(),
            MAX_BLOCKS_PER_PACKET,
            BandwidthConfig.isSnapshotDynamicMtuCheck(),
            Call::blockSnapshot
        );

        for(int i = queueIndex; i < end; i++){
            Building build = snapshotQueue.get(i);
            if(build == null || !build.isValid()) continue;

            itemStream.reset();
            itemData.writeInt(build.pos());
            itemData.writeShort(build.block.id);
            build.writeSync(itemWrites);
            itemData.flush();

            int len = itemStream.size();
            long hash64 = SnapshotPacker.fnv1a64(itemStream.getBytes(), 0, len);

            int pos = build.pos();
            BlockCacheEntry entry = blockCache.get(pos);
            boolean send;
            boolean forced = false;

            if(entry == null || entry.buildId != build.id){
                if(entry == null){
                    entry = new BlockCacheEntry();
                    blockCache.put(pos, entry);
                }
                entry.buildId = build.id;
                send = true;
                forced = true;
            }else{
                forced = (fullCycleCount - entry.lastForcedCycle) >= fullRefreshCycles;
                boolean changed = (hash64 != entry.lastHash64);
                if(!changed && !forced){
                    send = false;
                }else if(changed && !forced && slowProd && isSlowTierBlock(build) && (fullCycleCount - entry.lastSentCycle) < 2){
                    send = false;
                }else{
                    send = true;
                }
            }

            if(send){
                packer.append(itemStream.getBytes(), 0, len);
                entry.lastHash64 = hash64;
                entry.lastSentCycle = fullCycleCount;
                if(forced){
                    entry.lastForcedCycle = fullCycleCount;
                }
            }
        }

        queueIndex = end;
        packer.flush();
    }

    public void flushBuildHealthUpdates(IntSet buildHealthChanged, IntSeq healthSeq){
        healthSeq.clear();
        int maxBytes = Math.min(1200, BandwidthConfig.getSnapshotMaxUdpPayload() - 16);

        var iter = buildHealthChanged.iterator();
        while(iter.hasNext){
            int pos = iter.next();
            Building build = world.build(pos);
            if(build == null || !build.isValid()){
                lastSyncedHealth.remove(pos);
                continue;
            }

            float health = build.health;
            HealthCacheEntry entry = lastSyncedHealth.get(pos);
            float threshold = Math.max(1f, build.maxHealth * 0.01f);

            // Skip negligible health fluctuations unless buildId changed, or reaching 0 or full health.
            if(entry != null
                && entry.buildId == build.id
                && health > 0f
                && health < build.maxHealth
                && Math.abs(health - entry.health) < threshold
            ){
                continue;
            }

            healthSeq.add(pos, Float.floatToRawIntBits(health));
            if(entry == null){
                entry = new HealthCacheEntry();
                lastSyncedHealth.put(pos, entry);
            }
            entry.buildId = build.id;
            entry.health = health;

            if(healthSeq.size * 4 >= maxBytes){
                Call.buildHealthUpdate(healthSeq);
                healthSeq.clear();
            }
        }

        if(healthSeq.size > 0){
            Call.buildHealthUpdate(healthSeq);
        }

        buildHealthChanged.clear();
    }

    private static boolean isSlowTierBlock(Building build){
        return build.block instanceof GenericCrafter
            || build.block instanceof PowerGenerator
            || build.block instanceof Separator;
    }

    private void pruneStaleCache(){
        if(blockCache.size > 0){
            staleKeys.clear();
            var keys = blockCache.keys();
            while(keys.hasNext){
                int pos = keys.next();
                Building b = world.build(pos);
                if(b == null || !b.isValid()){
                    staleKeys.add(pos);
                }
            }
            for(int i = 0; i < staleKeys.size; i++){
                blockCache.remove(staleKeys.get(i));
            }
            staleKeys.clear();
        }

        if(lastSyncedHealth.size > 0){
            staleKeys.clear();
            var keys = lastSyncedHealth.keys();
            while(keys.hasNext){
                int pos = keys.next();
                Building b = world.build(pos);
                if(b == null || !b.isValid()){
                    staleKeys.add(pos);
                }
            }
            for(int i = 0; i < staleKeys.size; i++){
                lastSyncedHealth.remove(staleKeys.get(i));
            }
            staleKeys.clear();
        }
    }

    public void reset(){
        snapshotQueue.clear();
        blockCache.clear();
        staleKeys.clear();
        lastSyncedHealth.clear();
        sliceInCycle = 0;
        queueIndex = 0;
        fullCycleCount = 0;
    }
}
