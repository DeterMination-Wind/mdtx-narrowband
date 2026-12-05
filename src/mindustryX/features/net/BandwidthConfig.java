package mindustryX.features.net;

import arc.*;
import arc.math.*;
import mindustry.*;
import mindustry.net.*;
import mindustry.net.Administration.*;

import java.util.zip.*;

/**
 * Centralized server bandwidth optimization configuration (Line A).
 * All options are registered into {@link Administration.Config} for runtime console toggling and persistence.
 */
public final class BandwidthConfig{
    private static boolean initialized = false;

    public static final Config
        bwOptEnabled = new Config(
            "bwOptEnabled",
            "Master switch for server bandwidth optimizations. Set false to revert to vanilla behavior.",
            true,
            BandwidthConfig::onSyncToggleChanged
        ),
        lz4CompressionLevel = new Config(
            "lz4CompressionLevel",
            "Server LZ4 compression level (0 = fastCompressor, 1..17 = highCompressor).",
            6,
            ArcNetProvider::reloadServerCompressor
        ),
        lz4FallbackUncompressed = new Config(
            "lz4FallbackUncompressed",
            "Fallback to uncompressed packet framing when LZ4 output does not shrink payload.",
            true,
            ArcNetProvider::reloadServerCompressor
        ),
        snapshotMaxUdpPayload = new Config(
            "snapshotMaxUdpPayload",
            "Hard cap on compressed UDP snapshot payload bytes (clamped 900..1400).",
            1280
        ),
        snapshotMaxUncompressedSize = new Config(
            "snapshotMaxUncompressedSize",
            "Soft cap on uncompressed snapshot payload bytes (clamped 800..4096).",
            2048
        ),
        snapshotDynamicMtuCheck = new Config(
            "snapshotDynamicMtuCheck",
            "Enable dynamic LZ4 fast-probe MTU budgeting before flushing snapshot packets.",
            true
        ),
        streamChunkSize = new Config(
            "streamChunkSize",
            "TCP StreamChunk payload size in bytes for WorldStream/AssetStream (clamped 1024..12288).",
            8192
        ),
        worldStreamDeflateLevel = new Config(
            "worldStreamDeflateLevel",
            "Deflate compression level for WorldStream (clamped 1..9).",
            6
        ),
        entityDirtySyncEnabled = new Config(
            "entityDirtySyncEnabled",
            "Enable shared per-frame entity byte pool and dirty-detection sync with trailing frames and 3s heartbeat.",
            true,
            BandwidthConfig::onSyncToggleChanged
        ),
        entityRoundRobinDivisor = new Config(
            "entityRoundRobinDivisor",
            "Number of snapshot cycles for full round-robin fallback refresh of idle entities (clamped 5..300).",
            40
        ),
        entityDeadbandEnabled = new Config(
            "entityDeadbandEnabled",
            "Enable micro-jitter deadband filtering for non-shooting, non-player units.",
            true
        ),
        entityDeadbandPos = new Config(
            "entityDeadbandPos",
            "Unit position deadband threshold in 0.01px units (default 25 = 0.25px, clamped 0..200).",
            25
        ),
        entityDeadbandRot = new Config(
            "entityDeadbandRot",
            "Unit rotation deadband threshold in 0.1 degree units (default 15 = 1.5 deg, clamped 0..180).",
            15
        ),
        entityAoiEnabled = new Config(
            "entityAoiEnabled",
            "Enable 3-tier AOI viewport frequency scaling (never deletes units outside FoW).",
            true,
            BandwidthConfig::onSyncToggleChanged
        ),
        entityAoiMarginTiles = new Config(
            "entityAoiMarginTiles",
            "Tier 0 viewport expansion margin in tiles (clamped 0..120).",
            20
        ),
        entityAoiMidDivisor = new Config(
            "entityAoiMidDivisor",
            "Tier 1 mid-range AOI frequency divisor (default 2 = 1/2x, clamped 1..20).",
            2
        ),
        entityAoiFarDivisor = new Config(
            "entityAoiFarDivisor",
            "Tier 2 far-range AOI frequency divisor (default 5 = 1/5x, clamped 1..30).",
            5
        ),
        hiddenSnapshotMaxIds = new Config(
            "hiddenSnapshotMaxIds",
            "Max entity IDs per FoW HiddenSnapshotCallPacket chunk (clamped 32..280).",
            280
        ),
        blockTimeSlicedSync = new Config(
            "blockTimeSlicedSync",
            "Enable 30-slice (200ms) smooth blockSnapshot polling with 64-bit hash dirty detection.",
            true
        ),
        blockFullRefreshCycles = new Config(
            "blockFullRefreshCycles",
            "Full 6s cycles between forced blockSnapshot fallback refreshes (default 10 = 60s, clamped 1..60).",
            10
        ),
        blockProductionSlowTier = new Config(
            "blockProductionSlowTier",
            "Throttle pure production blocks (GenericCrafter/PowerGenerator/Separator) to 12s (every 2 full cycles).",
            true
        ),
        planPreviewDirtyMulticast = new Config(
            "planPreviewDirtyMulticast",
            "Enable same-team multicast, dirty hashing, and 3-cycle reliable clear for build plan previews.",
            true
        ),
        stateSnapshotActiveMs = new Config(
            "stateSnapshotActiveMs",
            "Minimum interval in ms for unchanged active stateSnapshot (clamped 200..1000).",
            500
        ),
        stateSnapshotPausedMs = new Config(
            "stateSnapshotPausedMs",
            "Minimum interval in ms for unchanged paused stateSnapshot (clamped 500..5000).",
            2000
        );

    private BandwidthConfig(){
    }

    /** Ensures class initialization so all Config entries are registered into Administration.Config.all. */
    public static void init(){
        if(!initialized){
            initialized = true;
            ArcNetProvider.reloadServerCompressor();
        }
    }

    private static void onSyncToggleChanged(){
        ArcNetProvider.reloadServerCompressor();
        if(Core.app != null){
            Core.app.post(() -> {
                if(Vars.netServer != null){
                    Vars.netServer.resetBandwidthOptimizers();
                }
            });
        }
    }

    public static boolean isEnabled(){
        return bwOptEnabled.bool();
    }

    public static int getLz4CompressionLevel(){
        if(!isEnabled()) return 0;
        return Mathf.clamp(lz4CompressionLevel.num(), 0, 17);
    }

    public static boolean isLz4FallbackUncompressed(){
        return isEnabled() && lz4FallbackUncompressed.bool();
    }

    public static int getSnapshotMaxUdpPayload(){
        return Mathf.clamp(snapshotMaxUdpPayload.num(), 900, 1400);
    }

    public static boolean isSnapshotDynamicMtuCheck(){
        return isEnabled() && snapshotDynamicMtuCheck.bool();
    }

    public static int getSnapshotMaxUncompressedSize(){
        if(!isSnapshotDynamicMtuCheck()){
            return Mathf.clamp(snapshotMaxUncompressedSize.num(), 800, 1200);
        }
        return Mathf.clamp(snapshotMaxUncompressedSize.num(), 800, 4096);
    }

    public static int getStreamChunkSize(){
        if(!isEnabled()) return 1024;
        return Mathf.clamp(streamChunkSize.num(), 1024, 12288);
    }

    public static int getWorldStreamDeflateLevel(){
        if(!isEnabled()) return Deflater.DEFAULT_COMPRESSION;
        return Mathf.clamp(worldStreamDeflateLevel.num(), 1, 9);
    }

    public static boolean isEntityDirtySyncEnabled(){
        return isEnabled() && entityDirtySyncEnabled.bool();
    }

    public static int getEntityRoundRobinDivisor(){
        return Mathf.clamp(entityRoundRobinDivisor.num(), 5, 300);
    }

    public static boolean isEntityDeadbandEnabled(){
        return isEnabled() && entityDeadbandEnabled.bool();
    }

    public static float getEntityDeadbandPos(){
        return Mathf.clamp(entityDeadbandPos.num(), 0, 200) * 0.01f;
    }

    public static float getEntityDeadbandRot(){
        return Mathf.clamp(entityDeadbandRot.num(), 0, 180) * 0.1f;
    }

    public static boolean isEntityAoiEnabled(){
        return isEnabled() && entityAoiEnabled.bool();
    }

    public static int getEntityAoiMarginTiles(){
        return Mathf.clamp(entityAoiMarginTiles.num(), 0, 120);
    }

    public static int getEntityAoiMidDivisor(){
        return Mathf.clamp(entityAoiMidDivisor.num(), 1, 20);
    }

    public static int getEntityAoiFarDivisor(){
        return Mathf.clamp(entityAoiFarDivisor.num(), 1, 30);
    }

    public static int getHiddenSnapshotMaxIds(){
        return Mathf.clamp(hiddenSnapshotMaxIds.num(), 32, 280);
    }

    public static boolean isBlockTimeSlicedSync(){
        return isEnabled() && blockTimeSlicedSync.bool();
    }

    public static int getBlockFullRefreshCycles(){
        return Mathf.clamp(blockFullRefreshCycles.num(), 1, 60);
    }

    public static boolean isBlockProductionSlowTier(){
        return isEnabled() && blockProductionSlowTier.bool();
    }

    public static boolean isPlanPreviewDirtyMulticast(){
        return isEnabled() && planPreviewDirtyMulticast.bool();
    }

    public static int getStateSnapshotActiveMs(){
        return Mathf.clamp(stateSnapshotActiveMs.num(), 200, 1000);
    }

    public static int getStateSnapshotPausedMs(){
        return Mathf.clamp(stateSnapshotPausedMs.num(), 500, 5000);
    }
}
