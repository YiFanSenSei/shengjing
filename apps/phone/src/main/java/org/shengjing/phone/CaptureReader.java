package org.shengjing.phone;

import android.media.AudioRecord;
import android.os.SystemClock;
import java.util.Arrays;
import org.shengjing.phone.ListeningSession.State;

/**
 * One worker, one user-started session. No timer, delayed service start, or retry across sessions.
 * All input buffers belong to the current open attempt; a retry starts with an empty window.
 */
abstract class CaptureReader {
    static final int HOP=4000, WINDOW=15600;
    static final long STALL_MS=5000, STABLE_MS=30000, HOUR_MS=3600000;
    private static final int[] BACKOFF_MS={500,2000};
    private final long[] retries=new long[6];
    private int attempts, slot;
    private long stableSince=-1;
    private State stage=State.MICROPHONE;

    interface Input extends AutoCloseable {
        boolean start();
        boolean silenced();
        int read(short[] chunk,int offset);
        @Override void close();
    }
    abstract Input open();
    abstract State access();
    abstract boolean active();
    abstract long revision();
    abstract void resetEvidence();
    abstract void progress(String detail);
    abstract void retry(State reason,int number,long at);
    abstract void window(float[] samples,long revision,long at);

    long now(){return SystemClock.elapsedRealtime();}
    void sleep(int ms) throws InterruptedException {Thread.sleep(ms);}

    // A few good reads, repeated opens or a suspended phone are not sustained recovery.
    private int backoff(long at){
        stableSince=-1;
        if(attempts>=BACKOFF_MS.length || (retries[slot]>=0 && at-retries[slot]<HOUR_MS))return -1;
        retries[slot]=at;
        slot=(slot+1)%retries.length;
        return BACKOFF_MS[attempts++];
    }

    /** Null indicates cancellation, never a request to restart the service. */
    final State run() throws InterruptedException {
        Arrays.fill(retries,-1L);
        try {
            while(active()){
                State blocked=access();
                if(blocked!=null || !active())return blocked;
                stage=State.MICROPHONE;
                try(Input input=open()){
                    // Android may have blocked in the constructor while the user tapped Stop.
                    if(!active())return null;
                    blocked=access();
                    if(blocked!=null || !active())return blocked;
                    boolean started;
                    try { started=input.start(); }
                    catch(IllegalStateException transientStart){ started=false; }
                    if(started){
                        stage=State.INPUT;
                        State terminal=stream(input);
                        if(terminal!=null || !active())return terminal;
                        // The client can have been silenced just as the read failed.
                        if(input.silenced())return State.SILENCED;
                    }
                }
                if(!active())return null;
                blocked=access();
                if(blocked!=null)return blocked;
                long at=now();
                int delay=backoff(at);
                if(delay<0)return stage;
                retry(stage,attempts,at);
                if(!active())return null;
                sleep(delay);
                // A pending short delay is not consent to reopen much later after suspension.
                if(now()-at>delay+STALL_MS)return stage;
            }
            return null;
        } catch(SecurityException revoked){
            return stage==State.INFERENCE?stage:State.PERMISSION;
        } catch(RuntimeException | LinkageError unsupported){
            return stage;
        }
    }

    // A null result is retryable only if this same session is still running.
    private State stream(Input input) throws InterruptedException {
        int pending=0, filled=0;
        long revision=revision(), lastWindow=now(), lastAudio=lastWindow, sampleAt=0;
        long checkAt=lastWindow, warningAt=lastWindow+3000;
        short[] chunk=new short[HOP];
        float[] samples=new float[WINDOW];
        resetEvidence();
        while(active()){
            long time=now();
            if(time>=checkAt){
                State blocked=access();
                if(blocked!=null)return blocked;
                if(input.silenced())return State.SILENCED;
                checkAt=time+1000;
            }
            long current=revision();
            if(current!=revision || time-lastAudio>ListeningMeter.GAP_MS){
                if(current!=revision){
                    lastWindow=time;
                    warningAt=lastWindow+3000;
                }
                if(current!=revision || filled!=0)resetEvidence();
                revision=current;
                pending=filled=0;
                sampleAt=0;
                stableSince=-1;
            }
            // Even a trickle of samples or a succession of disconnected hops must time out.
            if(time-lastWindow>=STALL_MS)return null;
            if(time>=warningAt){
                progress("收音停顿，正在检查麦克风。");
                warningAt=time+1000;
            }
            int count=input.read(chunk,pending);
            if(!active())return null;
            if(count==AudioRecord.ERROR_DEAD_OBJECT || count==AudioRecord.ERROR)return null;
            if(count<0 || count>chunk.length-pending)return State.INPUT;
            if(count==0){
                sleep(ListeningMeter.idleDelayMs(chunk.length-pending));
                continue;
            }
            lastAudio=now();
            if(lastAudio-lastWindow>=STALL_MS)return null;
            if(revision!=revision() || lastAudio-time>ListeningMeter.GAP_MS){
                resetEvidence();
                pending=filled=0;
                sampleAt=0;
                stableSince=-1;
                continue;
            }
            pending+=count;
            if(pending<chunk.length)continue;
            pending=0;
            if(sampleAt==0 || lastAudio-sampleAt>ListeningMeter.GAP_MS){
                if(filled!=0)resetEvidence();
                sampleAt=lastAudio;
                filled=0;
                stableSince=-1;
            }else sampleAt=Math.min(lastAudio,sampleAt+ListeningMeter.HOP_MS);
            System.arraycopy(samples,chunk.length,samples,0,samples.length-chunk.length);
            for(int i=0;i<chunk.length;i++)samples[samples.length-chunk.length+i]=chunk[i]/32768f;
            filled=Math.min(samples.length,filled+chunk.length);
            if(filled<samples.length)continue;
            lastWindow=lastAudio;
            warningAt=lastWindow+3000;
            if(stableSince<0)stableSince=lastWindow;
            if(lastWindow-stableSince>=STABLE_MS)attempts=0;
            if(active()){
                stage=State.INFERENCE;
                window(samples,revision,sampleAt);
                stage=State.INPUT;
                // Time blocked in inference is not evidence that the recorder failed.
                // The next pass still discards the old PCM and starts a fresh sequence.
                long done=now();
                if(done-lastAudio>ListeningMeter.GAP_MS){
                    lastWindow=done;
                    warningAt=done+3000;
                    stableSince=-1;
                }
            }
        }
        return null;
    }
}
