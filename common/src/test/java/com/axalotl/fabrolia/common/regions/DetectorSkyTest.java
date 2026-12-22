package com.axalotl.fabrolia.common.regions;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DetectorSkyTest {
    private static final class Layers extends DataLayerStorageMap<Layers> {
        Layers() { super(new Long2ObjectOpenHashMap<>()); }
        @Override public Layers copy() {
            var next = new Layers();
            next.map.putAll(map);
            return next;
        }
    }

    @Test void publishedSkySurvivesCopyOnWriteAndNextWindowSeesTheUpdate() {
        var pos = new BlockPos(-17, -2, 47);
        long key = SectionPos.asLong(pos);
        var updating = new Layers();
        var data = new DataLayer(4);
        data.set(15, 14, 15, 14);
        updating.setLayer(key, data);
        var published = updating.copy();
        published.disableCache();
        updating.copyDataLayer(key).set(15, 14, 15, 15);
        var next = updating.copy();
        next.disableCache();
        assertEquals(14, DetectorSky.read(published, next, pos, 15));
        assertEquals(15, DetectorSky.read(next, next, pos, 15));
    }

    @Test void aShutterCrossingASectionEdgeCannotUncoverAndCoverInDifferentSamples() {
        var west = new BlockPos(-1, 64, 7);
        var east = west.east();
        var before = new Layers();
        before.setLayer(SectionPos.asLong(west), new DataLayer(12));
        before.setLayer(SectionPos.asLong(east), new DataLayer(15));
        var after = new Layers();
        after.setLayer(SectionPos.asLong(west), new DataLayer(15));
        after.setLayer(SectionPos.asLong(east), new DataLayer(12));

        // The light worker publishes between two detectors, on opposite sides of x=0.
        assertEquals(12, DetectorSky.read(before, before, west, 12));
        assertEquals(15, DetectorSky.read(before, after, east, 12));
        assertEquals(12, DetectorSky.read(before, after, west, 15));
        assertEquals(12, DetectorSky.read(after, after, east, 12));
    }

    @Test void absentLayerOrUnchangedPublicationKeepsTheEnginesOwnReading() {
        var pos = new BlockPos(2, 64, 7);
        var before = new Layers();
        before.setLayer(SectionPos.asLong(pos), new DataLayer(12));
        assertEquals(14, DetectorSky.read(before, before, pos, 14));
        var after = before.copy();
        assertEquals(14, DetectorSky.read(before, after, pos, 14));
        after.copyDataLayer(SectionPos.asLong(pos)).set(3, 0, 7, 9);
        assertEquals(14, DetectorSky.read(before, after, pos, 14));
        assertEquals(13, DetectorSky.read(before, before.copy(), pos.below(16), 13));
        assertEquals(11, DetectorSky.read(before, null, pos, 11));
    }
}
