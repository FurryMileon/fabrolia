package com.axalotl.fabrolia.common.regions;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.SkyLightEngine;

/** The standard sky engine publishes cache-disabled, copy-on-write section maps. */
public final class DetectorSky {
    private DetectorSky() {}

    public interface Engine {
        LayerLightSectionStorage<?> fabrolia$skyStorage();
    }

    public interface Storage {
        DataLayerStorageMap<?> fabrolia$publishedSky();
    }

    static DataLayerStorageMap<?> capture(ServerLevel level) {
        var sky = level.getLightEngine().getLayerListener(LightLayer.SKY);
        if (!(sky instanceof SkyLightEngine) || !(sky instanceof Engine engine)
                || !(engine.fabrolia$skyStorage() instanceof Storage storage)) return null;
        return storage.fabrolia$publishedSky();
    }

    static int read(DataLayerStorageMap<?> before, DataLayerStorageMap<?> current, BlockPos pos, int live) {
        // Keep the normal light query (including mod hooks) unless a publication overtook us.
        if (current == null || current == before) return live;
        long section = SectionPos.asLong(pos);
        var layer = before.getLayer(section);
        var now = current.getLayer(section);
        if (layer == null || now == null || layer == now) return live;
        int x = SectionPos.sectionRelative(pos.getX());
        int y = SectionPos.sectionRelative(pos.getY());
        int z = SectionPos.sectionRelative(pos.getZ());
        int sky = layer.get(x, y, z);
        return sky == now.get(x, y, z) ? live : sky;
    }
}
