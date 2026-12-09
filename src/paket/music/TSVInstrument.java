/*
 * author: Santiago Ontañón Villar (Brain Games)
 */
package paket.music;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Per-tick (50Hz) PSG instrument definition for PAKET TSV songs.
 *
 * Supports both legacy volume-only instruments ("instruments:" /
 * "instruments-with-speed:") and extended descriptors ("instruments-ext:") with
 * arpeggios, pitch envelopes, glide, portamento, mixer envelopes, and hardware
 * envelopes.
 *
 * @author santi
 */
public class TSVInstrument {

    public static final int DEFAULT_HOLD_REPEAT = -1;

    // AY-3-8910 / AY-3-8912 hardware envelope shapes (register R13)
    public static final int ENV_NONE = -1;
    public static final int ENV_SAW_DOWN = 0x08;
    public static final int ENV_TRIANGLE_DOWN = 0x0A;
    public static final int ENV_SAW_UP = 0x0C;
    public static final int ENV_TRIANGLE_UP = 0x0E;
    public static final int DEFAULT_ENV_DIVISOR = 16;

    public static final int MIN_NOISE_PERIOD = 1;
    public static final int MAX_NOISE_PERIOD = 31;

    public static final class MixerStep {
        public static final MixerStep TONE = new MixerStep(true, false, MIN_NOISE_PERIOD, false);
        public static final MixerStep SILENT = new MixerStep(false, false, MIN_NOISE_PERIOD, false);
        public static final MixerStep ENV_ONLY = new MixerStep(false, false, MIN_NOISE_PERIOD, true);
        public static final MixerStep TONE_ENV = new MixerStep(true, false, MIN_NOISE_PERIOD, true);

        public final boolean tone;
        public final boolean noise;
        public final int noisePeriod;
        public final boolean envelope;

        private MixerStep(boolean tone, boolean noise, int noisePeriod, boolean envelope) {
            this.tone = tone;
            this.noise = noise;
            this.noisePeriod = noisePeriod;
            this.envelope = envelope;
        }

        public static MixerStep noise(int noisePeriod) {
            return new MixerStep(false, true, noisePeriod, false);
        }

        public static MixerStep toneAndNoise(int noisePeriod) {
            return new MixerStep(true, true, noisePeriod, false);
        }

        public static MixerStep noiseEnv(int noisePeriod) {
            return new MixerStep(false, true, noisePeriod, true);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof MixerStep)) return false;
            MixerStep other = (MixerStep) o;
            return tone == other.tone && noise == other.noise
                    && noisePeriod == other.noisePeriod && envelope == other.envelope;
        }

        @Override
        public int hashCode() {
            return Objects.hash(tone, noise, noisePeriod, envelope);
        }
    }

    public List<String> aliases = new ArrayList<>();

    // Volume envelope (kept compatible with legacy PAKET field names)
    public int speed = 0;
    public int repeat = DEFAULT_HOLD_REPEAT;
    public List<Integer> volume = new ArrayList<>();

    // Optional semitone arpeggio track
    public List<Integer> arpeggio = null;
    public int arpeggioSpeed = 0;
    public int arpeggioRepeat = DEFAULT_HOLD_REPEAT;

    // Optional fine period-offset (pitch envelope / vibrato / micro-detune) track
    public List<Integer> periodOffset = null;
    public int periodOffsetRepeat = DEFAULT_HOLD_REPEAT;

    // Optional tone/noise/hw_env mixer track
    public List<MixerStep> mixer = null;
    public int mixerRepeat = DEFAULT_HOLD_REPEAT;

    // Optional pitch transitions
    public int glideDivisor = 0;
    public int portamentoTicks = 0;

    // Optional AY-3-8910 / AY-3-8912 hardware envelope (R11-R13)
    public int envShape = ENV_NONE;
    public int envDivisor = DEFAULT_ENV_DIVISOR;
    public List<Integer> envPeriodOffset = null;
    public int envPeriodOffsetRepeat = DEFAULT_HOLD_REPEAT;

    public boolean hasVolSpeed() {
        return speed > 0;
    }

    public boolean hasVolLoop() {
        return repeat < DEFAULT_HOLD_REPEAT;
    }

    public boolean hasArpeggio() {
        return arpeggio != null && !arpeggio.isEmpty();
    }

    public boolean hasArpeggioSpeed() {
        return hasArpeggio() && arpeggioSpeed > 0;
    }

    public boolean hasPitchEnv() {
        return periodOffset != null && !periodOffset.isEmpty();
    }

    public boolean hasGlide() {
        return glideDivisor > 1;
    }

    public boolean hasPortamento() {
        return portamentoTicks > 0;
    }

    public boolean hasMixerEnv() {
        return mixer != null && !mixer.isEmpty();
    }

    public boolean hasHwEnv() {
        return envShape != ENV_NONE;
    }

    public boolean hasHwEnvOffset() {
        return hasHwEnv() && envPeriodOffset != null && !envPeriodOffset.isEmpty();
    }

    public void validate(String name) throws Exception {
        if (volume == null || volume.isEmpty()) {
            throw new Exception("Instrument " + name + " requires a non-empty volume envelope!");
        }
        if (speed < 0) {
            throw new Exception("Instrument " + name + " has negative volume speed: " + speed);
        }
        validateRepeat(name, "volume", volume.size(), repeat);
        if (hasArpeggio()) {
            if (arpeggioSpeed < 0) {
                throw new Exception("Instrument " + name + " has negative arpeggio speed: " + arpeggioSpeed);
            }
            validateRepeat(name, "arpeggio", arpeggio.size(), arpeggioRepeat);
        }
        if (hasPitchEnv()) {
            validateRepeat(name, "pitch", periodOffset.size(), periodOffsetRepeat);
        }
        if (hasMixerEnv()) {
            validateRepeat(name, "mixer", mixer.size(), mixerRepeat);
        }
        if (glideDivisor < 0) {
            throw new Exception("Instrument " + name + " has negative glide divisor: " + glideDivisor);
        }
        if (portamentoTicks < 0) {
            throw new Exception("Instrument " + name + " has negative portamento ticks: " + portamentoTicks);
        }
        if (hasHwEnv()) {
            if (envDivisor <= 0) {
                throw new Exception("Instrument " + name + " has non-positive hardware envelope divisor: " + envDivisor);
            }
            if (hasHwEnvOffset()) {
                validateRepeat(name, "hw_env_offset", envPeriodOffset.size(), envPeriodOffsetRepeat);
            }
        }
    }

    private static void validateRepeat(String name, String track, int length, int repeat) throws Exception {
        if (repeat >= 0 || (-repeat) > length) {
            throw new Exception("Invalid " + track + " repeat (" + repeat + ") for length " + length + " in instrument " + name);
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof TSVInstrument)) return false;
        TSVInstrument i2 = (TSVInstrument) o;
        return speed == i2.speed
                && repeat == i2.repeat
                && arpeggioSpeed == i2.arpeggioSpeed
                && arpeggioRepeat == i2.arpeggioRepeat
                && periodOffsetRepeat == i2.periodOffsetRepeat
                && mixerRepeat == i2.mixerRepeat
                && glideDivisor == i2.glideDivisor
                && portamentoTicks == i2.portamentoTicks
                && envShape == i2.envShape
                && envDivisor == i2.envDivisor
                && envPeriodOffsetRepeat == i2.envPeriodOffsetRepeat
                && Objects.equals(volume, i2.volume)
                && Objects.equals(arpeggio, i2.arpeggio)
                && Objects.equals(periodOffset, i2.periodOffset)
                && Objects.equals(mixer, i2.mixer)
                && Objects.equals(envPeriodOffset, i2.envPeriodOffset);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                speed, repeat, volume,
                arpeggio, arpeggioSpeed, arpeggioRepeat,
                periodOffset, periodOffsetRepeat,
                mixer, mixerRepeat,
                glideDivisor, portamentoTicks,
                envShape, envDivisor, envPeriodOffset, envPeriodOffsetRepeat);
    }
}
