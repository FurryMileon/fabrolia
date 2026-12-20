package com.axalotl.fabrolia.common.mixin.orderid;

import com.axalotl.fabrolia.common.regions.DetectorEpochHolder;
import com.axalotl.fabrolia.common.regions.DetectorOrderClock;
import com.axalotl.fabrolia.common.regions.OrderIds;
import com.axalotl.fabrolia.common.utils.ProximityRosterTransform;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.DaylightDetectorBlock;
import net.minecraft.world.level.block.entity.DaylightDetectorBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(DaylightDetectorBlock.class)
abstract class DaylightOrderMixin {
    @WrapMethod(method = "tickEntity")
    private static void fabrolia$sampleOrderEpoch(Level level, BlockPos pos, BlockState state,
            DaylightDetectorBlockEntity detector, Operation<Void> original) {
        long epoch = level instanceof ServerLevel serverLevel ? OrderIds.detectorEpoch(serverLevel) : -1;
        if (epoch < 0) {
            original.call(level, pos, state, detector);
            return;
        }

        DetectorEpochHolder holder = (DetectorEpochHolder) detector;
        long memo = DetectorOrderClock.memo(epoch);
        long last = holder.fabrolia$lastDetectorEpoch();
        if (ProximityRosterTransform.nativeDaylightDetector()
                && state.getBlock().getClass() == DaylightDetectorBlock.class) {
            if (last == memo) return;
            var pulse = OrderIds.detectorPulse((ServerLevel) level, epoch);
            if (pulse == null) {
                original.call(level, pos, state, detector);
                return;
            }
            holder.fabrolia$setDetectorEpoch(memo);
            if (last == Long.MIN_VALUE && !OrderIds.firstDetectorDue((ServerLevel) level)) return;
            int sky = level.getBrightness(LightLayer.SKY, pos);
            int power = pulse.power(sky, state.getValue(DaylightDetectorBlock.INVERTED));
            if (state.getValue(DaylightDetectorBlock.POWER) != power) {
                level.setBlockAndUpdate(pos, state.setValue(DaylightDetectorBlock.POWER, power));
            }
            return;
        }
        // A foreign hook still sees tickEntity on every visit. A null sample in
        // an active scope suppresses only the vanilla 20-tick refresh.
        DetectorOrderClock.Sample sample = null;
        if (last != memo) {
            sample = OrderIds.detectorSample((ServerLevel) level, epoch);
            if (sample == null) {
                original.call(level, pos, state, detector);
                return;
            }
            holder.fabrolia$setDetectorEpoch(memo);
            if (last == Long.MIN_VALUE && !OrderIds.firstDetectorDue((ServerLevel) level)) sample = null;
        }
        var previous = OrderIds.enterDetector(new OrderIds.DetectorScope(level.environmentAttributes(), pos, sample));
        try {
            original.call(level, pos, state, detector);
        } finally {
            OrderIds.enterDetector(previous);
        }
    }

    @WrapOperation(method = "updateSignalStrength", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getEffectiveSkyBrightness(Lnet/minecraft/core/BlockPos;)I"))
    private static int fabrolia$snapshotSky(Level level, BlockPos pos, Operation<Integer> original) {
        var scope = OrderIds.currentDetector(level.environmentAttributes(), pos);
        return scope == null || scope.sample() == null ? original.call(level, pos)
                : Math.max(level.getBrightness(LightLayer.SKY, pos) - scope.sample().skyDarken(), 0);
    }

    @WrapOperation(method = "updateSignalStrength", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/attribute/EnvironmentAttributeSystem;getValue(Lnet/minecraft/world/attribute/EnvironmentAttribute;Lnet/minecraft/core/BlockPos;)Ljava/lang/Object;"))
    private static Object fabrolia$snapshotSun(EnvironmentAttributeSystem environment,
            EnvironmentAttribute<?> attribute, BlockPos pos, Operation<Object> original) {
        // Only the sun angle is sampled; any other attribute a mod reads here stays live.
        if (attribute != EnvironmentAttributes.SUN_ANGLE) return original.call(environment, attribute, pos);
        var scope = OrderIds.currentDetector(environment, pos);
        return scope == null || scope.sample() == null ? original.call(environment, attribute, pos)
                : scope.sample().sunAngle();
    }
}
