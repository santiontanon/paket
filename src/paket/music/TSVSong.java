/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package paket.music;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import paket.compiler.PAKETConfig;
import paket.pak.PAKGame;
import paket.pak.PAKSong;

/**
 *
 * @author santi
 */
public class TSVSong {
    public static final int N_CHANNELS = 3;
    public static final int MAX_SLIDE_TICKS = 127;
    private static final int SLIDE_LEGATO_FLAG = 0x80;
    private static final int PSG_VOL_REG_BASE = 8;
    private static final int MAX_PSG_VOLUME = 15;
    private static final String ASM_CMD_SKIP = "  db MUSIC_CMD_SKIP";
    private static final String ASM_TIME_STEP_FLAG = "MUSIC_CMD_TIME_STEP_FLAG";
    
    public String fileName = null;
    public List<TSVNote> channels[];
    public int loopBackTime = -1;
    public List<String> subSongsPlayed = new ArrayList<>();
    
    
    @SuppressWarnings("unchecked")
    public TSVSong() {
        channels = new List[N_CHANNELS];
        for(int i = 0;i<N_CHANNELS;i++) {
            channels[i] = new ArrayList<>();
        }
    }


    @SuppressWarnings("unchecked")
    public TSVSong(TSVSong s) {
        fileName = s.fileName;
        loopBackTime = s.loopBackTime;
        subSongsPlayed.addAll(s.subSongsPlayed);
        channels = new List[N_CHANNELS];
        for(int i = 0;i<N_CHANNELS;i++) {
            channels[i] = new ArrayList<>();
            for(TSVNote n:s.channels[i]) {
                channels[i].add(new TSVNote(n));
            }
        }
    }

    public static String sanitizeAsmId(String name) {
        return name.trim().toUpperCase().replaceAll("[^A-Z0-9]+", "_").replaceAll("^_+|_+$", "");
    }
    
    
    public void addNote(TSVNote note, int channel) {
        channels[channel].add(note);
    }
    
    
    public int getDuration() {
        int duration = 0;
        for(int c = 0;c<channels.length;c++) {
            duration = Math.max(duration, channelLength(c));
        }
        return duration;
    }
    
    
    public int channelLength(int channel) {
        int l = 0;
        for(TSVNote n:channels[channel]) {
            l+=n.duration;
        }
        return l;
    }
    
    
    public int getNextIndex(int channel) {
        return channels[channel].size();
    }
    
    
    public void transpose(int shift) {
        for(int i = 0;i<3;i++) {
            for(TSVNote n:channels[i]) {
                if (n.absoluteNote >= 0) n.absoluteNote+=shift;
            }
        }
    }
    
    
    public void convertToAssembler(String songName, List<Integer> notesUsed, String constantsInclude, boolean inlineDrumsAnyCh, PrintStream w, TSVMusicParser parser, PAKGame game, PAKETConfig config) throws Exception
    {
        String instrumentName[] = new String[N_CHANNELS];
        int index[] = new int[N_CHANNELS];
        int channelTime[] = new int[N_CHANNELS];
        int currentTime = 0;
        boolean loopBackPrinted = false;
        List<String> lines = new ArrayList<>();
        
        for(int i = 0;i<N_CHANNELS;i++) {
            instrumentName[i] = TSVMusicParser.SQUARE_WAVE;
            index[i] = 0;
            channelTime[i] = 0;
        }
        currentTime = 0;
        
        lines.add(constantsInclude);
        lines.add("  org #0000");
        lines.add(songName + ":");
        
        boolean repeatStart = false;
        while(true) {
            boolean done = true;
            boolean advanceTime = true;
            if (currentTime == loopBackTime && !loopBackPrinted) {
                lines.add(songName + "_loop:");
                loopBackPrinted = true;
            }
            for(int i = 0;i<N_CHANNELS;i++) {
                if (index[i]<channels[i].size()) {
                    done = false;
                    if (currentTime >= channelTime[i]) {
                        // channel note:
                        TSVNote note = channels[i].get(index[i]);
                        index[i]++;
                        
                        if (note.absoluteNote == TSVNote.NOTHING) {
                            // do nothing
                            channelTime[i] += note.duration;
                        } else if (note.absoluteNote == -1) {
                            // silence: shadow-buffer replayer marks channel inactive while preserving instrument
                            lines.add("  db " + (PSG_VOL_REG_BASE + i) + ", 0");
                            channelTime[i] += note.duration;
                            if (note.duration == 0) {
                                advanceTime = false;
                            }
                        } else if (note.absoluteNote == TSVNote.SFX) {
                            if (parser.sfxs.containsKey(note.sfx)) {
                                lines.add("  db MUSIC_CMD_PLAY_SFX, MUSIC_SFX_" + sanitizeAsmId(note.sfx));
                            } else {
                                throw new Exception("Undefined SFX!: " + note.sfx);
                            }
                            channelTime[i] += note.duration;
                            if (note.duration == 0) {
                                advanceTime = false;
                            }
                        } else if (note.absoluteNote == TSVNote.INLINE_DRUM) {
                            if (!parser.sfxs.containsKey(note.sfx)) {
                                throw new Exception("Undefined inline drum SFX!: " + note.sfx);
                            }
                            if (inlineDrumsAnyCh) {
                                lines.add("  db MUSIC_CMD_PLAY_INLINE_DRUM, " + i + ", MUSIC_SFX_" + sanitizeAsmId(note.sfx));
                            } else {
                                lines.add("  db MUSIC_CMD_PLAY_INLINE_DRUM, MUSIC_SFX_" + sanitizeAsmId(note.sfx));
                            }
                            channelTime[i] += note.duration;
                            if (note.duration == 0) {
                                advanceTime = false;
                            }
                        } else if (note.absoluteNote == TSVNote.START_REPEAT) {
                            lines.add("  db MUSIC_CMD_REPEAT, " + note.volume);
                            advanceTime = false;
                            break;
                        } else if (note.absoluteNote == TSVNote.END_REPEAT) {
                            lines.add("  db MUSIC_CMD_END_REPEAT");
                            advanceTime = false;
                            repeatStart = true;
                            break;
                        } else if (note.absoluteNote == TSVNote.CLEAR_TRANSPOSE) {
                            throw new Exception("Transpose commands not yet supported!");
                        } else if (note.absoluteNote == TSVNote.TRANSPOSE_UP) {
                            throw new Exception("Transpose commands not yet supported!");
                        } else if (note.absoluteNote == TSVNote.PLAY_SONG) {
                            // playSong ends the song, so anything else other
                            // channels do at this time step must go before it
                            // (except another playSong, or they would wait for
                            // each other forever; the first one wins):
                            boolean othersPending = false;
                            for(int j = 0;j<N_CHANNELS;j++) {
                                if (j != i && index[j]<channels[j].size() && currentTime >= channelTime[j] &&
                                    channels[j].get(index[j]).absoluteNote != TSVNote.PLAY_SONG) {
                                    othersPending = true;
                                }
                            }
                            if (othersPending) {
                                index[i]--;  // try again in the next pass
                                advanceTime = false;
                                continue;
                            }
                            PAKSong song = game.getOrCreateSong(note.sfx, PAKSong.TYPE_TSV, config);
                            int offset = game.songs.indexOf(song);
                            lines.add("  db MUSIC_CMD_PLAY_SONG, " + note.duration + ", " + offset * 2);
                        } else if (note.absoluteNote == TSVNote.SET_VOLUME) {
                            lines.add("  db MUSIC_CMD_SET_VOLUME" + (i+1) + ", " + (MAX_PSG_VOLUME - note.volume));
                            advanceTime = false;
                        } else {
                            String canonicalInst = parser.resolveInstrumentName(note.instrumentName);
                            if (canonicalInst == null) {
                                throw new Exception("Undefined instrument " + note.instrumentName);
                            }
                            boolean sameInstrument = instrumentName[i].equals(canonicalInst);
                            // We also include the instruments in repeat starts, just in case:
                            if (!sameInstrument || repeatStart) {
                                lines.add("  db MUSIC_CMD_SET_INSTRUMENT, MUSIC_INSTRUMENT_" + sanitizeAsmId(canonicalInst) + ", " + i);
                                instrumentName[i] = canonicalInst;
                            }
                            if (note.slideTicks > 0) {
                                if (note.slideTicks > MAX_SLIDE_TICKS) {
                                    throw new Exception("slide(" + note.slideTicks + ") exceeds max " + MAX_SLIDE_TICKS);
                                }
                                int slideArg = note.slideTicks | (sameInstrument ? SLIDE_LEGATO_FLAG : 0);
                                lines.add("  db MUSIC_CMD_SLIDE, " + i + ", " + slideArg);
                            }
                            int noteIdx = notesUsed.indexOf(note.absoluteNote);
                            if (noteIdx < 0) {
                                throw new Exception("Note " + note.absoluteNote + " not found in notesUsed table!");
                            }
                            lines.add("  db MUSIC_CMD_PLAY_INSTRUMENT_CH" + (i+1) + ", " + (noteIdx * 2));
                            channelTime[i] += note.duration;
                            if (note.duration == 0) {
                                advanceTime = false;
                            }
                        }
                    }
                } else {
                    if (currentTime < channelTime[i]) done = false;
                }
            }
            if (done) break;
            if (advanceTime) {
                lines.add(ASM_CMD_SKIP);
                currentTime++;
                repeatStart = false;
            }
        }
        if (loopBackTime==-1) {
            lines.add("  db MUSIC_CMD_END");
        } else {
            lines.add("  db MUSIC_CMD_GOTO");
            lines.add("  dw (" + songName + "_loop - " + songName + ")");
        }
        
        // Optimize lines: fold standalone MUSIC_CMD_SKIP into previous time-step-capable command,
        // and trim unreachable commands after MUSIC_CMD_PLAY_SONG:
        boolean done = false;
        for(int i = 0;i<lines.size();i++) {
            if (done) {
                lines.remove(i);
                i--;
                continue;
            }
            if (i > 0 && lines.get(i).equals(ASM_CMD_SKIP)) {
                String previous = lines.get(i - 1);
                if (!previous.contains(ASM_TIME_STEP_FLAG) && isTimeStepFoldable(previous)) {
                    int commaIdx = previous.indexOf(',');
                    String newLine = previous.substring(0, commaIdx) + " + " + ASM_TIME_STEP_FLAG + previous.substring(commaIdx);
                    lines.set(i - 1, newLine);
                    lines.remove(i);
                    i--;
                    continue;
                }
            }
            if (lines.get(i).startsWith("  db MUSIC_CMD_PLAY_SONG")) {
                done = true;
            }
        }
        
        // write lines:
        for(String line:lines) w.println(line);
    }

    private static boolean isTimeStepFoldable(String line) {
        return line.startsWith("  db MUSIC_CMD_PLAY_SFX,")
                || line.startsWith("  db MUSIC_CMD_PLAY_INLINE_DRUM,")
                || line.startsWith("  db MUSIC_CMD_PLAY_INSTRUMENT_CH")
                || line.equals("  db 8, 0")
                || line.equals("  db 9, 0")
                || line.equals("  db 10, 0");
    }
    
    
    public void findNotesUsedBySong(int transposeRange, List<Integer> notes)
    {
        for(int c = 0;c<3;c++) {
            for(TSVNote n:channels[c]) {
                if (n.absoluteNote >= 0) {
                    for(int i = 0;i<=transposeRange;i++) {
                        if (!notes.contains(n.absoluteNote+i)) notes.add(n.absoluteNote+i);
                    }
                }
            }
        }
    }
    
    
    public boolean usesSetVolume()
    {
        for(int c = 0;c<3;c++) {
            for(TSVNote n:channels[c]) {
                if (n.absoluteNote == TSVNote.SET_VOLUME) {
                    return true;
                }
            }
        }
        return false;
    }
    
    
    public TSVSong generateSubSong(int start, int end, String nextSongName, int nextSongTempo) {
        TSVSong s = new TSVSong();
        for(int i = 0;i<N_CHANNELS;i++) {
            int repeats = 0;
            int time = 0;
            for(TSVNote n:channels[i]) {
                if (time >= start && time < end) {
                    if (s.channels[i].isEmpty()) {
                        // first note:
                        if (repeats > 0 || (time == start && n.slideTicks > 0)) {
                            // Cannot break in the middle of a repeat or right before a slide():
                            return null;
                        }
                        if (time > start) {
                            // insert an empty note to fill in the time:
                            TSVNote note = new TSVNote(time - start);  // creates a "silence" note
                            note.absoluteNote = TSVNote.NOTHING;  // overwrites it to be "nothing"
                            s.channels[i].add(note);
                        }
                    }
                    TSVNote n2 = new TSVNote(n);
                    if (time + n2.duration > end) {
                        n2.duration = end - time;
                    }
                    s.channels[i].add(n2);
                }
                if (n.absoluteNote == TSVNote.START_REPEAT) {
                    repeats += 1;
                } else if (n.absoluteNote == TSVNote.END_REPEAT) {
                    repeats -= 1;
                }                    
                if (time < end && time + n.duration >= end) {
                    if (repeats > 0) {
                        // Cannot break in the middle of a repeat:
                        return null;
                    }
                }
                time += n.duration;
            }
        }
        if (nextSongName != null) {
//            int timeToCut = s.channelLength(N_CHANNELS - 1) - (end - start);
//            System.out.println("timeToCut: " + start + " -> " + end + ": " + timeToCut);
            TSVNote n = new TSVNote(nextSongName, nextSongTempo);
            n.absoluteNote = TSVNote.PLAY_SONG;
            for(int i = 0;i<N_CHANNELS;i++) {
                if (!s.channels[i].isEmpty()) {
                    TSVNote lastNote = s.channels[i].get(s.channels[i].size()-1);
                    if (lastNote.duration > 0) {
                        lastNote.duration -= 1;  // to make sure the playSong command does not mess up song tempo
                    }
                }
            }
            // The playSong command goes in the last channel, so that channel
            // must reach the last time step of the part, even if its notes stop
            // earlier, or it has none (e.g., a note that started before the part):
            int missingTime = (end - start - 1) - s.channelLength(N_CHANNELS - 1);
            if (missingTime > 0) {
                TSVNote note = new TSVNote(missingTime);
                note.absoluteNote = TSVNote.NOTHING;
                s.channels[N_CHANNELS - 1].add(note);
            }
            s.channels[N_CHANNELS - 1].add(n);
        }
        return s;
    }
    
    
    public boolean halveTempoIfPossible()
    {
        for(int i = 0;i<N_CHANNELS;i++) {
            for(TSVNote n:channels[i]) {
                if ((n.duration % 2) != 0 || n.slideTicks > 0) {
                    return false;
                }
            }
        }

        for(int i = 0;i<N_CHANNELS;i++) {
            for(TSVNote n:channels[i]) {
                n.duration /= 2;
            }
        }
        
        return true;
    }
}
