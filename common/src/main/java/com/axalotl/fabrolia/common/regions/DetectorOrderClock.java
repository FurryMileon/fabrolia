package com.axalotl.fabrolia.common.regions;

import net.minecraft.util.Mth;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Main publishes live inputs. An epoch uses the last inputs available before its boundary. An
 * island that reaches an epoch before Main has crossed into it reads the live input and seals
 * the epoch with it, so every detector of that epoch sees one input; Main keeps a sealed epoch.
 * Deliberate timing deviation: an input Main publishes after such a read, still before the
 * boundary, reaches the next epoch. A seal is never replaced by an earlier epoch's reader.
 */
public final class DetectorOrderClock {
    private static final int HISTORY = 8;
    private final AtomicReferenceArray<Pulse> history = new AtomicReferenceArray<>(HISTORY);
    private volatile Live live;

    public record Sample(long dayTime, float sunAngle, int skyDarken) {}
    private record Live(long epoch, long phase, Sample sample) {}

    private volatile Pulse lastLit;

    /** Main still samples every frame for early readers, including when no detector
     * has ticked yet. A stopped calendar need not allocate a new snapshot. */
    Sample inputs(long dayTime, float angle, int darkness) {
        Live previous = live;
        if (previous != null) {
            Sample s = previous.sample;
            if (s.dayTime == dayTime && s.sunAngle == angle && s.skyDarken == darkness) return s;
        }
        return new Sample(dayTime, angle, darkness);
    }

    /** Sealing captures only the inputs. Only an illuminated, non-inverted
     * detector needs the angle response. The local sky value is never cached. */
    public final class Pulse {
        private final long epoch;
        private final Sample sample;
        // The low nibble (zero light) is always zero, so -1 is never a result.
        private volatile long normal = -1;

        private Pulse(long epoch, Sample sample) {
            this.epoch = epoch;
            this.sample = sample;
        }

        public int power(int skyLight, boolean inverted) {
            int effective = Math.clamp(skyLight - sample.skyDarken, 0, 15);
            if (inverted) return 15 - effective;
            if (effective == 0) return 0;
            long curve = normal;
            if (curve == -1) curve = resolve();
            return (int) (curve >>> (effective * 4)) & 15;
        }

        private long resolve() {
            // Readers may race on the first use. Each computes the same word;
            // publish it before advertising this pulse to later epochs.
            Pulse prior = lastLit;
            if (prior != null && prior.sample.sunAngle == sample.sunAngle) return normal = prior.normal;
            float angle = sample.sunAngle * Mth.DEG_TO_RAD;
            float target = angle < (float) Math.PI ? 0.0F : (float) (Math.PI * 2.0);
            float scale = Mth.cos(angle + (target - angle) * 0.2F);
            long curve = 0;
            if (scale > 0) {
                for (int light = 1; light <= 15; light++) {
                    int power = Math.round(light * scale);
                    curve |= (long) power << (4 * light);
                }
            }
            normal = curve;
            lastLit = this;
            return curve;
        }
    }

    static long epoch(long slot) {
        return Math.floorDiv(slot, 20L);
    }

    long epochAt(long slot) {
        Live current = live;
        return current == null ? -1 : epoch(slot + current.phase);
    }

    /**
     * Main publishes after vanilla advanced the world clock for its frame, and work Main does
     * in a frame reaches island units from the next slot on. Deliberate timing deviation: the
     * boundary is the slot after Main's frame with world time divisible by 20, one slot after
     * the wall-epoch daylight gate, so Main-started clocks keep vanilla's parity to detectors.
     */
    void publishMainFrame(long wallSlot, long frameSlot, long mainWorldTime, Sample inputs) {
        if (LandingGate.DETECTORS) {
            // Design study 10: Main's writes of a tick land before the island units of that tick,
            // so the boundary is the slot of Main's frame with world time divisible by 20, and
            // its sample is the input of that frame. Islands wait for it at the landing ceiling.
            publish(wallSlot, frameSlot, mainWorldTime, inputs, Math.floorMod(mainWorldTime, 20L) == 0);
            return;
        }
        publish(wallSlot, frameSlot, mainWorldTime - 1, inputs, false);
    }

    /**
     * On Main's clock epochs count game ticks: Main publishes the inputs of game tick {@code tick}
     * before islands may run it, and an epoch takes the inputs of its first tick, the one divisible
     * by 20, as vanilla's detectors sample at game time divisible by 20.
     */
    void publishGameTick(long tick, Sample inputs) {
        publish(tick, tick, tick, inputs, Math.floorMod(tick, 20L) == 0);
    }

    /** {@code slotGameTime} is the game time of {@code frameSlot}'s tick. */
    void publish(long wallSlot, long frameSlot, long slotGameTime, Sample inputs) {
        publish(wallSlot, frameSlot, slotGameTime, inputs, false);
    }

    /** {@code boundaryFrame}: this frame's own input is the sample of the epoch it opens. */
    private void publish(long wallSlot, long frameSlot, long slotGameTime, Sample inputs, boolean boundaryFrame) {
        Live previous = live;
        // The first publication fixes the boundary to the slot whose game time is divisible by
        // 20. On a slow Main, the same cadence continues for islands that keep advancing.
        long phase = previous == null ? Math.floorMod(slotGameTime - frameSlot, 20L) : previous.phase;
        long current = epoch(wallSlot + phase);
        if (previous != null && current == previous.epoch && previous.sample == inputs) return;
        if (previous == null) {
            store(current, inputs);
        } else if (current > previous.epoch) {
            // Complete the elapsed boundaries with the last input actually available before
            // them. Late units still see the same input as their peers that ran on time.
            boolean own = boundaryFrame && epoch(frameSlot + phase) == current;
            for (long past = Math.max(previous.epoch + 1, current - HISTORY + 1); past <= current; past++) {
                store(past, own && past == current ? inputs : previous.sample);
            }
        }
        live = new Live(current, phase, inputs);
    }

    /** Main only. Keeps an epoch an early island sealed, and never replaces a later epoch. */
    private void store(long epoch, Sample sample) {
        int index = (int) epoch & (HISTORY - 1);
        Pulse entry = history.get(index);
        if (entry != null && entry.epoch >= epoch) return;
        var stored = new Pulse(epoch, sample);
        // A failed exchange means an island sealed this index meanwhile; reread it.
        while ((entry == null || entry.epoch < epoch) && !history.compareAndSet(index, entry, stored)) {
            entry = history.get(index);
        }
    }

    Sample sample(long epoch) {
        Pulse boundary = pulse(epoch);
        return boundary == null ? null : boundary.sample;
    }

    Pulse pulse(long epoch) {
        Live current = live;
        if (current == null) return null;
        int index = (int) epoch & (HISTORY - 1);
        Pulse entry = history.get(index);
        if (entry != null && entry.epoch == epoch) return entry;
        if (epoch <= current.epoch) return null;
        // A later epoch at this index is a leading island's seal: keep it. This epoch's entry is
        // beyond the retained history, so a lagging reader uses the live input unsealed.
        Pulse early = new Pulse(epoch, current.sample);
        if (entry != null && entry.epoch > epoch) return early;
        // Main has not crossed into this epoch: seal it with the live input. One attempt; whoever
        // won (Main's store or another island's seal) is read back, never waited for.
        if (history.compareAndSet(index, entry, early)) return early;
        entry = history.get(index);
        return entry != null && entry.epoch == epoch ? entry : early;
    }

    public static long memo(long epoch) {
        return -2 - epoch; // Disjoint from normal wall epochs and the initial sentinel.
    }
}
