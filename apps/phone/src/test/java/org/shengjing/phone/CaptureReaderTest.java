package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.shengjing.phone.ListeningSession.State.*;
import static org.shengjing.phone.CaptureReader.HOUR_MS;

import android.media.AudioRecord;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.shengjing.phone.ListeningSession.State;

/** The production read loop with a monotonic fake clock and deterministic microphone. No PCM files. */
public class CaptureReaderTest {
    private static class Rig extends CaptureReader {
        long clock, version, last=-1, windows;
        int opens, starts, closed, retries, warnings, reads, resets;
        volatile boolean alive=true;
        State denied;
        boolean silenced;
        int startupErrors;
        int capacity;
        long stopAt=Long.MAX_VALUE;

        @Override Input open(){
            assertEquals("A recorder must close before replacement",closed,opens);
            opens++;
            return new Input(){
                @Override public boolean start(){ return ++starts>startupErrors; }
                @Override public boolean silenced(){ return silenced; }
                @Override public int bufferSamples(){ return capacity; }
                @Override public int read(short[] chunk,int offset){
                    reads++;
                    return supply(chunk,offset);
                }
                @Override public void close(){ closed++; }
            };
        }
        int supply(short[] chunk,int offset){
            clock+=250;
            Arrays.fill(chunk,offset,chunk.length,(short)(opens+version));
            return chunk.length-offset;
        }
        @Override State access(){ return denied; }
        @Override long now(){ return clock; }
        @Override void sleep(int millis) throws InterruptedException { clock+=millis; }
        @Override boolean active(){ return alive && clock<=stopAt; }
        @Override long revision(){ return version; }
        @Override void retry(State reason,int number,long at){
            assertEquals(opens,closed);
            assertTrue(reason==MICROPHONE || reason==INPUT);
            assertTrue(number==1 || number==2);
            retries++;
        }
        @Override void resetEvidence(){ resets++; }
        @Override void progress(String detail){ warnings++; }
        @Override boolean window(float[] samples,long revision,long at){
            assertEquals(version,revision);
            assertEquals(WINDOW,samples.length);
            assertTrue(at>last);
            float value=(opens+version)/32768f;
            assertEquals(value,samples[0],0);
            assertEquals(value,samples[samples.length-1],0);
            windows++;
            last=at;
            if(at>=stopAt)alive=false;
            return true;
        }
    }

    @Test public void fullDayWithHourlyDeadRecordersAndShortUiStalls() throws Exception {
        var day=new Rig(){
            final CaptureInbox queue=new CaptureInbox();
            final SoundDetector.Result result=new SoundDetector.Result();
            long delivered,discarded;
            @Override int supply(short[] chunk,int offset){
                int count=super.supply(chunk,offset);
                return clock%HOUR_MS==0 && clock<stopAt ? AudioRecord.ERROR_DEAD_OBJECT : count;
            }
            @Override boolean window(float[] samples,long revision,long at){
                super.window(samples,revision,at);
                queue.offer(new CaptureInbox.Window(revision,at,-48,4,result));
                // Hold the UI for twelve windows, then consume only the bounded tail.
                if((windows-1)%7200<12)return true;
                CaptureInbox.Delivery item;
                while((item=queue.poll())!=null){
                    assertTrue(at-item.window().at()<=ListeningMeter.EXPIRY_MS);
                    discarded+=item.discarded();
                    delivered++;
                }
                return true;
            }
        };
        day.stopAt=24*HOUR_MS;
        assertNull(day.run());
        assertEquals(day.stopAt,day.last);
        assertEquals(24,day.opens);
        assertEquals(24,day.closed);
        assertEquals(23,day.retries);
        // Initial fill loses three hops. Each fault costs one read, two hops' backoff and a fresh fill.
        assertEquals(345600-3-23*6,day.windows);
        assertEquals(48*8,day.discarded);
        assertEquals(day.windows,day.delivered+day.discarded);
        assertNull(day.queue.poll());
    }

    @Test public void startBackoffIsBoundedAndEachFailedInputIsReleased() throws Exception {
        Rig rig=new Rig();
        rig.startupErrors=10;
        assertEquals(MICROPHONE,rig.run());
        assertEquals(2,rig.retries);
        assertEquals(2500,rig.clock);
        assertEquals(3,rig.opens);
        assertEquals(3,rig.closed);
        assertEquals(0,rig.reads);
    }

    @Test public void noReadsOrATrickleCannotHoldTheServiceForever() throws Exception {
        for(int amount:new int[]{0,1,4000}){
            Rig rig=new Rig(){
                @Override int supply(short[] chunk,int offset){ clock+=amount==4000?720:25; return amount; }
            };
            assertEquals(INPUT,rig.run());
            assertEquals(2,rig.retries);
            assertEquals(3,rig.closed);
            assertTrue(rig.clock>=17500 && rig.clock<=18000);
            assertTrue(rig.warnings>=3 && rig.warnings<=6);
            assertEquals(0,rig.windows);
        }
    }

    @Test public void errorsAreLimitedEvenIfTheRecorderReturnsSomeGoodSamples() throws Exception {
        for(int spacing:new int[]{30000,31000}){
            Rig rig=new Rig(){
                @Override int supply(short[] chunk,int offset){
                    if(reads%(spacing/250+1)==0)return AudioRecord.ERROR;
                    return super.supply(chunk,offset);
                }
            };
            // The first full window is at 1 s. A run of only 30 s hasn't established 30 s of results.
            assertEquals(INPUT,rig.run());
            assertEquals(spacing==30000?2:6,rig.retries);
            assertEquals(rig.opens,rig.closed);
            assertTrue(rig.clock<HOUR_MS);
        }
    }

    @Test public void changingSettingsCannotKeepAnEmptyRecorderAliveForever() throws Exception {
        Rig rig=new Rig(){
            @Override int supply(short[] chunk,int offset){
                if(reads%4==0)version++;
                return 0;
            }
        };
        rig.stopAt=20000;
        assertEquals(INPUT,rig.run());
        assertEquals(17500,rig.clock);
        assertEquals(2,rig.retries);
        assertEquals(3,rig.closed);
        assertEquals(0,rig.windows);
    }

    @Test public void badParametersInferenceFailureAndDeniedAccessAreNeverRetried() throws Exception {
        for(int error:new int[]{AudioRecord.ERROR_BAD_VALUE,AudioRecord.ERROR_INVALID_OPERATION,-77,4001}){
            Rig rig=new Rig(){ @Override int supply(short[] x,int off){ return error; } };
            assertEquals(INPUT,rig.run());
            assertEquals(1,rig.closed);
        }
        Rig broken=new Rig(){
            @Override boolean window(float[] samples,long revision,long at){throw new IllegalStateException();}
        };
        assertEquals(INFERENCE,broken.run());
        assertEquals(1,broken.closed);
        Rig revoked=new Rig(){ @Override int supply(short[] x,int off){throw new SecurityException();} };
        assertEquals(PERMISSION,revoked.run());
        assertEquals(1,revoked.closed);
        Rig invalid=new Rig(){ @Override Input open(){ throw new IllegalArgumentException(); } };
        assertEquals(MICROPHONE,invalid.run());
        assertEquals(0,invalid.retries);
    }

    @Test public void permissionMuteAndLongSleepCancelThePendingReopen() throws Exception {
        for(State deniedAtWake:new State[]{PERMISSION,SILENCED,null}){
            Rig rig=new Rig(){
                @Override void sleep(int delay){
                    denied=deniedAtWake;
                    clock+=deniedAtWake==null?delay+STALL_MS+1:delay;
                }
            };
            rig.startupErrors=1;
            assertEquals(deniedAtWake==null?MICROPHONE:deniedAtWake,rig.run());
            assertEquals(1,rig.starts);
            assertEquals(1,rig.opens);
        }
        Rig deniedOnOpen=new Rig(){
            @Override Input open(){ denied=PERMISSION;return super.open(); }
        };
        assertEquals(PERMISSION,deniedOnOpen.run());
        assertEquals(0,deniedOnOpen.starts);
        assertEquals(1,deniedOnOpen.closed);
        Rig muted=new Rig(){
            @Override int supply(short[] chunk,int offset){ silenced=true;return AudioRecord.ERROR; }
        };
        assertEquals(SILENCED,muted.run());
        assertEquals(0,muted.retries);
        Rig silencedFromStart=new Rig();
        silencedFromStart.silenced=true;
        assertEquals(SILENCED,silencedFromStart.run());
        assertEquals(0,silencedFromStart.reads);
    }

    @Test public void stopFromAnotherThreadDuringBackoffOrOpenCannotStartRecording() throws Exception {
        for(boolean duringOpen:new boolean[]{true,false}){
            CountDownLatch ready=new CountDownLatch(1),proceed=new CountDownLatch(1);
            var rig=new Rig(){
                void waitForStop(){
                    ready.countDown();
                    try { assertTrue(proceed.await(3,TimeUnit.SECONDS)); }
                    catch(InterruptedException interrupted){ throw new AssertionError(interrupted); }
                }
                @Override Input open(){
                    if(duringOpen && retries>0)waitForStop();
                    return super.open();
                }
                @Override void sleep(int delay){ if(!duringOpen)waitForStop(); }
            };
            rig.startupErrors=1;
            FutureTask<State> task=new FutureTask<>(rig::run);
            new Thread(task,"capture-stop-test").start();
            try { assertTrue(ready.await(3,TimeUnit.SECONDS)); }
            finally { rig.alive=false;proceed.countDown(); }
            assertNull(task.get(3,TimeUnit.SECONDS));
            assertEquals(1,rig.starts);
            assertEquals(duringOpen?2:1,rig.closed);
            assertEquals(0,rig.windows);
        }
    }

    @Test public void shortReadsAndSettingChangesDiscardTheHalfFilledWindow() throws Exception {
        Rig rig=new Rig(){
            @Override int supply(short[] chunk,int offset){
                clock+=125;
                Arrays.fill(chunk,offset,offset+2000,(short)(opens+version));
                if(reads==7)version++;
                return 2000;
            }
        };
        rig.stopAt=1875;
        assertNull(rig.run());
        assertEquals(1,rig.windows);
        assertEquals(1875,rig.last);
        assertEquals(0,rig.retries);
    }

    @Test public void slowInferenceRefillsWithoutMistakingComputeTimeForAMicrophoneFault() throws Exception {
        Rig rig=new Rig(){
            @Override boolean window(float[] samples,long revision,long at){
                super.window(samples,revision,at);
                if(windows==1)clock+=6000;
                return true;
            }
        };
        rig.stopAt=8000;
        assertNull(rig.run());
        assertEquals(2,rig.windows);
        assertEquals(8000,rig.last);
        assertEquals(1,rig.opens);
        assertEquals(0,rig.retries);
        assertTrue(rig.resets>=2);
    }

    @Test public void emptyOrIntermittentSignalCannotRenewTheTwoRetries() throws Exception {
        for(boolean intermittent:new boolean[]{false,true}){
            Rig rig=new Rig(){
                @Override int supply(short[] chunk,int offset){
                    if(reads%161==0)return AudioRecord.ERROR_DEAD_OBJECT;
                    int n=super.supply(chunk,offset);
                    if(!intermittent || reads%80<8)Arrays.fill(chunk,(short)0);
                    return n;
                }
                @Override boolean window(float[] samples,long revision,long at){
                    windows++;
                    return Double.isFinite(org.shengjing.core.AudioDiagnostics.rmsDbfs(samples));
                }
            };
            assertEquals(INPUT,rig.run());
            assertEquals(2,rig.retries);
            assertEquals(3,rig.closed);
            assertEquals(3*157,rig.windows);
        }
    }

    @Test public void newRevisionOrSuspensionDropsDeviceBacklogBeforeRefilling() throws Exception {
        for(boolean settings:new boolean[]{true,false})for(boolean full:new boolean[]{true,false}){
            var rig=new Rig(){
                int old;
                boolean empty;
                @Override int supply(short[] chunk,int offset){
                    if(old>0){
                        // Old audio already waiting in the OS. It returns immediately in short reads.
                        assertEquals(0,offset);
                        int n=Math.min(1500,old);
                        Arrays.fill(chunk,0,n,(short)-7);
                        old-=n;
                        return n;
                    }
                    if(empty){ empty=false;return 0; }
                    return super.supply(chunk,offset);
                }
                @Override boolean window(float[] samples,long revision,long at){
                    super.window(samples,revision,at);
                    for(float sample:samples)assertEquals((opens+version)/32768f,sample,0f);
                    if(windows==1){
                        if(settings)version++;
                        else clock+=6500;
                        old=full?capacity:3500;
                        empty=!full;
                    }else alive=false;
                    return true;
                }
            };
            rig.capacity=16000;
            rig.stopAt=12000;
            assertNull(rig.run());
            assertEquals(2,rig.windows);
            assertEquals(2000+(settings?0:6500)+(full?0:125),rig.last);
            assertEquals(1,rig.closed);
            assertEquals(0,rig.retries);
        }
    }

    @Test public void repeatedShortInferenceDelaysAlsoFlushAccumulatedBacklog() throws Exception {
        Rig rig=new Rig(){
            @Override int supply(short[] chunk,int offset){
                if(reads<5 || reads>8)return super.supply(chunk,offset);
                Arrays.fill(chunk,reads==5?(short)1:(short)-9);
                return chunk.length;
            }
            @Override boolean window(float[] samples,long revision,long at){
                super.window(samples,revision,at);
                if(windows<=2)clock+=500;
                else for(float sample:samples)assertEquals(1f/32768,sample,0f);
                return true;
            }
        };
        rig.capacity=8000;
        rig.stopAt=3000;
        assertNull(rig.run());
        assertEquals(3,rig.windows);
        assertEquals(3000,rig.last);
        assertEquals(0,rig.retries);
    }

    @Test public void staleDataFromAReadCrossingAChangeIsNeverPublished() throws Exception {
        for(boolean settings:new boolean[]{true,false}){
            Rig rig=new Rig(){
                @Override int supply(short[] chunk,int offset){
                    if(reads==4){
                        if(settings)version++;
                        else clock+=800;
                    }
                    if(reads==4 || reads==5){
                        Arrays.fill(chunk,(short)-1);
                        return chunk.length;
                    }
                    return super.supply(chunk,offset);
                }
            };
            rig.capacity=4000;
            rig.stopAt=settings?1750:2550;
            assertNull(rig.run());
            assertEquals(1,rig.windows);
            assertEquals(rig.stopAt,rig.last);
            assertEquals(0,rig.retries);
        }
    }

    @Test public void failedBufferDrainStillHonoursMuteErrorsAndCancellation() throws Exception {
        for(State reason:new State[]{SILENCED,INPUT,null}){
            Rig rig=new Rig(){
                @Override int supply(short[] chunk,int offset){
                    if(reads==3)version++;
                    if(reads==4){
                        if(reason==null)alive=false;
                        silenced=reason==SILENCED;
                        return reason==INPUT ? AudioRecord.ERROR_BAD_VALUE : AudioRecord.ERROR;
                    }
                    return super.supply(chunk,offset);
                }
            };
            rig.capacity=16000;
            rig.stopAt=5000;
            assertEquals(reason,rig.run());
            assertEquals(0,rig.windows);
            assertEquals(1,rig.closed);
            assertEquals(0,rig.retries);
        }
    }
}
