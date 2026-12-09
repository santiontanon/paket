/*
 * author: Santiago Ontañón Villar (Brain Games)
 */
package paket.music;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import paket.pak.PAKGame;
import paket.pak.PAKSFX;
import paket.platforms.Platform;

/**
 * Analyzes TSV songs and generates Z80 feature flags, instrument descriptors,
 * deduplicated envelope streams, music SFX table, and trimmed note period table.
 */
public class TSVMusicExporter {
    private static final int MAX_INSTRUMENTS = 256;
    private static final int MAX_SFXS = 128;
    private static final int MAX_NOTES = 128;
    private static final int FIRST_DYNAMIC_CMD_ID = 11;
    private static final int ENV_PITCH_BIAS = 128;
    private static final int ENV_MAX_BYTE = 0xfd; // #FE=ENV_CMD_LOOP, #FF=ENV_CMD_HOLD
    private static final int MAX_GLIDE_DIVISOR = 128;
    private static final int MIXER_BIT_TONE = 0x20;
    private static final int MIXER_BIT_NOISE = 0x40;
    private static final int MIXER_BIT_HW_ENV = 0x80;
    private static final int MIXER_NOISE_MASK = 0x1f;
    private static final int PSG_MIXER_IO_MASK_BITS = 0xc0;

    public final List<Integer> notesUsed = new ArrayList<>();
    public boolean contiguousNoteTable;
    public boolean inlineDrumsAnyCh;

    private final Set<String> usedInstruments = new LinkedHashSet<>();
    private final Set<String> usedSfxs = new LinkedHashSet<>();
    private boolean useSetVolume, useRepeat, usePlaySong, useSfx, useInlineDrums;
    private boolean useVolSpeed, useVolLoop, useArpeggios, useArpSpeed;
    private boolean usePitchEnv, useGlide, usePortamento, useMixerEnv, useHwEnv, useHwEnvOffset;

    public TSVMusicExporter(List<TSVSong> songs, TSVMusicParser parser) throws Exception {
        usedInstruments.add(TSVMusicParser.SQUARE_WAVE); // always index 0
        Set<Integer> rawNotes = new LinkedHashSet<>();

        for (TSVSong song : songs) {
            for (int ch = 0; ch < TSVSong.N_CHANNELS; ch++) {
                for (TSVNote n : song.channels[ch]) {
                    if (n.absoluteNote == TSVNote.SET_VOLUME) {
                        useSetVolume = true;
                    } else if (n.absoluteNote == TSVNote.START_REPEAT || n.absoluteNote == TSVNote.END_REPEAT) {
                        useRepeat = true;
                    } else if (n.absoluteNote == TSVNote.PLAY_SONG) {
                        usePlaySong = true;
                    } else if (n.absoluteNote == TSVNote.SFX) {
                        if (!parser.sfxs.containsKey(n.sfx)) {
                            throw new Exception("Undefined SFX in " + song.fileName + ": " + n.sfx);
                        }
                        useSfx = true;
                        usedSfxs.add(n.sfx);
                    } else if (n.absoluteNote == TSVNote.INLINE_DRUM) {
                        PAKSFX drumSfx = parser.sfxs.get(n.sfx);
                        if (drumSfx == null) {
                            throw new Exception("Undefined inline drum SFX in " + song.fileName + ": " + n.sfx);
                        }
                        if (drumSfx.fileType == PAKSFX.AYFX) {
                            throw new Exception("Inline drum '" + n.sfx + "' in " + song.fileName
                                    + " cannot use an AYFX file; use inline or PAK .asm/.bin SFX.");
                        }
                        useInlineDrums = true;
                        if (ch != 2) inlineDrumsAnyCh = true;
                        usedSfxs.add(n.sfx);
                    } else if (n.absoluteNote >= 0) {
                        rawNotes.add(n.absoluteNote);
                        if (n.slideTicks > 0) usePortamento = true;
                        String canonical = parser.resolveInstrumentName(n.instrumentName);
                        if (canonical == null) {
                            throw new Exception("Undefined instrument in " + song.fileName + ": " + n.instrumentName);
                        }
                        usedInstruments.add(canonical);
                    }
                }
            }
        }

        if (usedInstruments.size() > MAX_INSTRUMENTS) {
            throw new Exception("Too many music instruments (" + usedInstruments.size() + " > " + MAX_INSTRUMENTS + ")");
        }
        int minArp = 0, maxArp = 0;
        Map<String, String> seenInst = new HashMap<>();
        for (String name : usedInstruments) {
            checkUniqueAsmId(seenInst, name, "MUSIC_INSTRUMENT_");
            TSVInstrument inst = parser.instruments.get(name);
            if (inst.hasVolSpeed()) useVolSpeed = true;
            if (inst.hasVolLoop()) useVolLoop = true;
            if (inst.hasArpeggio()) {
                useArpeggios = true;
                if (inst.hasArpeggioSpeed()) useArpSpeed = true;
                for (int off : inst.arpeggio) {
                    minArp = Math.min(minArp, off);
                    maxArp = Math.max(maxArp, off);
                }
            }
            if (inst.hasPitchEnv()) usePitchEnv = true;
            if (inst.hasGlide()) useGlide = true;
            if (inst.hasPortamento()) usePortamento = true;
            if (inst.hasMixerEnv()) useMixerEnv = true;
            if (inst.hasHwEnv()) useHwEnv = true;
            if (inst.hasHwEnvOffset()) useHwEnvOffset = true;
        }

        if (!rawNotes.isEmpty()) {
            contiguousNoteTable = useArpeggios || usePortamento;
            if (contiguousNoteTable) {
                int lo = Math.max(0, Collections.min(rawNotes) + minArp);
                int hi = Math.min(TSVNote.noteFrequencies.length - 1, Collections.max(rawNotes) + maxArp);
                for (int n = lo; n <= hi; n++) notesUsed.add(n);
            } else {
                notesUsed.addAll(rawNotes);
                Collections.sort(notesUsed);
            }
        }
        if (notesUsed.size() > MAX_NOTES) {
            throw new Exception("Too many notes in note_period_table (" + notesUsed.size() + " > " + MAX_NOTES + ")");
        }
        if (usedSfxs.size() > MAX_SFXS) {
            throw new Exception("Too many music SFXs (" + usedSfxs.size() + " > " + MAX_SFXS + ")");
        }
    }

    public void populateAssemblerVariables(
            HashMap<String, String> vars, TSVMusicParser parser, Platform platform, PAKGame game) throws Exception {
        StringBuilder instConsts = new StringBuilder();
        int idx = 0;
        for (String name : usedInstruments) {
            instConsts.append("MUSIC_INSTRUMENT_").append(TSVSong.sanitizeAsmId(name)).append(": equ ").append(idx++).append('\n');
        }

        StringBuilder cmdConsts = new StringBuilder();
        int nextCmd = FIRST_DYNAMIC_CMD_ID;
        if (useSetVolume) {
            for (int c = 1; c <= TSVSong.N_CHANNELS; c++) {
                cmdConsts.append("MUSIC_CMD_SET_VOLUME").append(c).append(": equ ").append(nextCmd++).append(" + MUSIC_CMD_FLAG\n");
            }
        }
        if (useSfx) cmdConsts.append("MUSIC_CMD_PLAY_SFX: equ ").append(nextCmd++).append(" + MUSIC_CMD_FLAG\n");
        if (useInlineDrums) cmdConsts.append("MUSIC_CMD_PLAY_INLINE_DRUM: equ ").append(nextCmd++).append(" + MUSIC_CMD_FLAG\n");
        if (usePortamento) cmdConsts.append("MUSIC_CMD_SLIDE: equ ").append(nextCmd++).append(" + MUSIC_CMD_FLAG\n");

        Map<String, String> seenSfx = new HashMap<>();
        int sfxIdx = 0;
        for (String name : usedSfxs) {
            String asmId = checkUniqueAsmId(seenSfx, name, "MUSIC_SFX_");
            game.sfxs.add(parser.sfxs.get(name));
            cmdConsts.append("MUSIC_SFX_").append(asmId).append(": equ ").append(sfxIdx++ * 2).append('\n');
        }

        vars.put("PSG_MIXER_IO_MASK", String.format("#%02x", platform.basePSGReg7Value & PSG_MIXER_IO_MASK_BITS));
        vars.put("PSG_MIXER_TONE_ONLY_ALL", String.format("#%02x", platform.basePSGReg7Value & 0xff));
        writeFeatureFlags(vars);
        vars.put("MUSIC_INSTRUMENT_CONSTANTS", instConsts.toString());
        vars.put("MUSIC_COMMAND_CONSTANTS", cmdConsts.toString());
        vars.put("MUSIC_INSTRUMENT_TABLES", buildTables(parser, platform));
        vars.put("NOTE_PERIOD_TABLE", buildNotePeriodTable(platform));
    }

    public boolean refreshPlaySongFlag(List<TSVSong> songs, HashMap<String, String> vars) {
        if (usePlaySong) return false;
        for (TSVSong song : songs) {
            for (int ch = 0; ch < TSVSong.N_CHANNELS; ch++) {
                for (TSVNote n : song.channels[ch]) {
                    if (n.absoluteNote == TSVNote.PLAY_SONG) {
                        usePlaySong = true;
                        writeFeatureFlags(vars);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public String summary(Platform platform) {
        return "TSV Music summary: instruments=" + usedInstruments.size()
                + ", sfxs=" + usedSfxs.size()
                + ", notes=" + notesUsed.size() + (contiguousNoteTable ? " (contiguous)" : " (sparse)")
                + ", PSG=" + platform.PSGMasterFrequency + "Hz";
    }

    private void writeFeatureFlags(HashMap<String, String> vars) {
        StringBuilder flags = new StringBuilder();
        putFlag(vars, flags, "MUSIC_USE_SET_VOLUME", useSetVolume);
        putFlag(vars, flags, "MUSIC_USE_ARPEGGIOS", useArpeggios);
        putFlag(vars, flags, "MUSIC_USE_ARP_SPEED", useArpSpeed);
        putFlag(vars, flags, "MUSIC_USE_REPEAT", useRepeat);
        putFlag(vars, flags, "MUSIC_USE_SFX", useSfx);
        putFlag(vars, flags, "MUSIC_USE_PLAY_SONG", usePlaySong);
        putFlag(vars, flags, "MUSIC_USE_VOL_SPEED", useVolSpeed);
        putFlag(vars, flags, "MUSIC_USE_VOL_LOOP", useVolLoop);
        putFlag(vars, flags, "MUSIC_USE_PITCH_ENV", usePitchEnv);
        putFlag(vars, flags, "MUSIC_USE_GLIDE", useGlide);
        putFlag(vars, flags, "MUSIC_USE_PORTAMENTO", usePortamento);
        putFlag(vars, flags, "MUSIC_USE_MIXER_ENV", useMixerEnv);
        putFlag(vars, flags, "MUSIC_USE_HW_ENV", useHwEnv);
        putFlag(vars, flags, "MUSIC_USE_HW_ENV_OFFSET", useHwEnvOffset);
        putFlag(vars, flags, "MUSIC_USE_INLINE_DRUMS", useInlineDrums);
        putFlag(vars, flags, "MUSIC_INLINE_DRUMS_ANY_CH", inlineDrumsAnyCh);
        vars.put("MUSIC_FEATURE_FLAGS", flags.toString());
    }

    private static void putFlag(HashMap<String, String> vars, StringBuilder flags, String name, boolean on) {
        String v = on ? "1" : "0";
        vars.put(name, v);
        flags.append(name).append(": equ ").append(v).append('\n');
    }

    private String buildTables(TSVMusicParser parser, Platform platform) {
        Map<String, String> volStreams = new LinkedHashMap<>(), volLbl = new LinkedHashMap<>();
        Map<String, String> arpStreams = new LinkedHashMap<>(), arpLbl = new LinkedHashMap<>();
        Map<String, String> pitchStreams = new LinkedHashMap<>(), pitchLbl = new LinkedHashMap<>();
        Map<String, String> mixerStreams = new LinkedHashMap<>(), mixerLbl = new LinkedHashMap<>();
        Map<String, String> hwOffStreams = new LinkedHashMap<>(), hwOffLbl = new LinkedHashMap<>();

        for (String name : usedInstruments) {
            TSVInstrument inst = parser.instruments.get(name);
            volLbl.put(name, internStream(volStreams, "vol_env_", formatStream(inst.volume, inst.repeat, 1, 0, name + " vol")));
            if (useArpeggios && inst.hasArpeggio()) {
                arpLbl.put(name, internStream(arpStreams, "arp_env_", formatStream(inst.arpeggio, inst.arpeggioRepeat, 2, 0, name + " arp")));
            }
            if (usePitchEnv && inst.hasPitchEnv()) {
                List<Integer> scaled = new ArrayList<>(inst.periodOffset.size());
                for (int off : inst.periodOffset) scaled.add(platform.scalePSGPeriodOffset(off));
                pitchLbl.put(name, internStream(pitchStreams, "pitch_env_", formatStream(scaled, inst.periodOffsetRepeat, 1, ENV_PITCH_BIAS, name + " pitch")));
            }
            if (useMixerEnv && inst.hasMixerEnv()) {
                List<Integer> encoded = new ArrayList<>(inst.mixer.size());
                for (TSVInstrument.MixerStep step : inst.mixer) encoded.add(encodeMixerStep(step, platform));
                mixerLbl.put(name, internStream(mixerStreams, "mixer_env_", formatStream(encoded, inst.mixerRepeat, 1, 0, name + " mixer")));
            }
            if (useHwEnvOffset && inst.hasHwEnvOffset()) {
                hwOffLbl.put(name, internStream(hwOffStreams, "hw_env_off_", formatStream(inst.envPeriodOffset, inst.envPeriodOffsetRepeat, 1, ENV_PITCH_BIAS, name + " hw_env_off")));
            }
        }

        StringBuilder out = new StringBuilder("instrument_descriptor_table:\n");
        int idx = 0;
        for (String name : usedInstruments) {
            TSVInstrument inst = parser.instruments.get(name);
            out.append("    ; ").append(idx++).append(": ").append(name).append('\n');
            out.append("    dw ").append(volLbl.get(name)).append('\n');
            if (useVolSpeed) out.append("    db ").append(inst.speed).append('\n');
            if (useArpeggios) {
                out.append("    dw ").append(arpLbl.getOrDefault(name, "0")).append('\n');
                if (useArpSpeed) out.append("    db ").append(inst.arpeggioSpeed).append('\n');
            }
            if (usePitchEnv) out.append("    dw ").append(pitchLbl.getOrDefault(name, "0")).append('\n');
            if (useGlide) {
                if (inst.glideDivisor > MAX_GLIDE_DIVISOR) {
                    throw new IllegalArgumentException("glideDivisor > " + MAX_GLIDE_DIVISOR + " for " + name);
                }
                out.append("    db ").append(inst.glideDivisor).append('\n');
            }
            if (usePortamento) {
                if (inst.portamentoTicks > TSVSong.MAX_SLIDE_TICKS) {
                    throw new IllegalArgumentException("portamentoTicks > " + TSVSong.MAX_SLIDE_TICKS + " for " + name);
                }
                out.append("    db ").append(inst.portamentoTicks).append('\n');
            }
            if (useMixerEnv) out.append("    dw ").append(mixerLbl.getOrDefault(name, "0")).append('\n');
            if (useHwEnv) {
                if (inst.envDivisor < 1 || inst.envDivisor > MAX_GLIDE_DIVISOR) {
                    throw new IllegalArgumentException("envDivisor out of 1.." + MAX_GLIDE_DIVISOR + " for " + name);
                }
                out.append("    db ").append(inst.envShape == TSVInstrument.ENV_NONE
                        ? "ENV_SHAPE_NONE" : String.format("#%02x", inst.envShape)).append('\n');
                out.append("    db ").append(inst.envDivisor).append('\n');
                if (useHwEnvOffset) out.append("    dw ").append(hwOffLbl.getOrDefault(name, "0")).append('\n');
            }
        }

        appendStreams(out, volStreams);
        if (useArpeggios) appendStreams(out, arpStreams);
        if (usePitchEnv) appendStreams(out, pitchStreams);
        if (useMixerEnv) appendStreams(out, mixerStreams);
        if (useHwEnvOffset) appendStreams(out, hwOffStreams);

        if (!usedSfxs.isEmpty()) {
            out.append("\nmusic_sfx_table:\n");
            for (String name : usedSfxs) {
                out.append("    dw ").append(parser.sfxs.get(name).name).append('\n');
            }
        }
        return out.toString();
    }

    private String buildNotePeriodTable(Platform platform) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < notesUsed.size(); i++) {
            int p = TSVNote.PSGNotePeriod(notesUsed.get(i), platform.PSGMasterFrequency);
            p = Math.max(Platform.MIN_PSG_PERIOD, Math.min(Platform.MAX_PSG_TONE_PERIOD, p));
            sb.append(i % 8 == 0 ? "\n    db " : ",  ").append((p >> 8) & 0x0f).append(',').append(p & 0xff);
        }
        return sb.append('\n').toString();
    }

    private static String internStream(Map<String, String> pool, String prefix, String bytes) {
        return pool.computeIfAbsent(bytes, k -> prefix + pool.size());
    }

    private static void appendStreams(StringBuilder out, Map<String, String> streams) {
        if (streams.isEmpty()) return;
        out.append('\n');
        for (Map.Entry<String, String> e : streams.entrySet()) {
            out.append(e.getValue()).append(":\n    db ").append(e.getKey()).append('\n');
        }
    }

    private static int encodeMixerStep(TSVInstrument.MixerStep step, Platform platform) {
        int b = 0;
        if (step.tone) b |= MIXER_BIT_TONE;
        if (step.noise) {
            b |= MIXER_BIT_NOISE
                    | (platform.scalePSGPeriod(step.noisePeriod, Platform.MIN_PSG_PERIOD, Platform.MAX_PSG_NOISE_PERIOD)
                    & MIXER_NOISE_MASK);
        }
        if (step.envelope) b |= MIXER_BIT_HW_ENV;
        return b;
    }

    private static String formatStream(List<Integer> vals, int repeat, int scale, int bias, String ctx) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < vals.size(); i++) {
            if (i > 0) sb.append(", ");
            int v = vals.get(i) * scale + bias;
            if (v < 0 || v > ENV_MAX_BYTE) {
                throw new IllegalArgumentException("Encoded byte " + v + " out of 0.." + ENV_MAX_BYTE + " for " + ctx);
            }
            sb.append(v);
        }
        return repeat == TSVInstrument.DEFAULT_HOLD_REPEAT
                ? sb.append(", ENV_CMD_HOLD").toString()
                : sb.append(", ENV_CMD_LOOP, ").append(-repeat).toString();
    }

    private static String checkUniqueAsmId(Map<String, String> seen, String name, String prefix) throws Exception {
        String id = TSVSong.sanitizeAsmId(name);
        String prev = seen.put(id, name);
        if (prev != null) {
            throw new Exception("'" + prev + "' and '" + name + "' collide as " + prefix + id);
        }
        return id;
    }
}
