package org.shengjing.phone;

import android.media.AudioRecord;
import android.media.AudioFormat;
import android.media.MediaRecorder;
import android.os.Build;

/** The capture worker alone owns, closes and reopens the recorder. */
final class PhoneMicrophone implements CaptureReader.Input {
    private final AudioRecord recorder;

    PhoneMicrophone(android.content.Context context){
        int minimum=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
        if(minimum<=0)throw new IllegalArgumentException("Unsupported microphone format");
        if(context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw new SecurityException();
        recorder=new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,Math.max(minimum,32000));
    }

    @Override public boolean start(){
        if(recorder.getState()!=AudioRecord.STATE_INITIALIZED)return false;
        recorder.startRecording();
        return recorder.getRecordingState()==AudioRecord.RECORDSTATE_RECORDING;
    }

    @Override public boolean silenced(){
        if(Build.VERSION.SDK_INT<29)return false;
        var config=recorder.getActiveRecordingConfiguration();
        return config!=null && config.isClientSilenced();
    }

    @Override public int bufferSamples(){
        // The recorder is mono, so one frame is one short.
        int frames=recorder.getBufferSizeInFrames();
        if(frames<=0)throw new IllegalStateException("Invalid microphone buffer");
        return frames;
    }

    @Override public int read(short[] chunk,int offset){
        return recorder.read(chunk,offset,chunk.length-offset,AudioRecord.READ_NON_BLOCKING);
    }

    @Override public void close(){
        try { recorder.stop(); }
        catch(RuntimeException alreadyStopped){ /* Always release, including a failed start. */ }
        recorder.release();
    }
}
