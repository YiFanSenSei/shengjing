package org.shengjing.phone;

import android.util.Base64;
import java.nio.ByteBuffer;
import org.json.JSONException;
import org.json.JSONObject;
import org.shengjing.core.Policy;

/** Relative decision times and three target scores, only during an explicit field round. */
final class FieldWindows {
    private static final Policy.Kind[] ORDER={Policy.Kind.KNOCK,Policy.Kind.DOORBELL,Policy.Kind.ALARM};
    private static final int ROW_BYTES=13, MAX_ROWS=16384;
    private final ByteBuffer rows=ByteBuffer.allocate(ROW_BYTES*MAX_ROWS);
    private final ByteBuffer doorbellProbe=ByteBuffer.allocate(MAX_ROWS);
    private boolean truncated;

    void add(long elapsedMs, float[] scores, String[] reasons, byte probe) {
        if(elapsedMs<0)return;
        if(rows.remaining()<ROW_BYTES || elapsedMs>Integer.MAX_VALUE){truncated=true;return;}
        rows.putInt((int)elapsedMs);
        doorbellProbe.put(probe);
        for(Policy.Kind kind:ORDER){
            int i=kind.ordinal();
            float score=scores[i];
            boolean valid=Float.isFinite(score) && score>=0 && score<=1;
            rows.putShort((short)(valid?Math.round(score*1000):-1));
            rows.put(valid?code(reasons[i]):0);
        }
    }
    private static byte code(String reason){
        if(reason==null)return 0;
        switch(reason){
            case "below_threshold":return 1;
            case "same_event":return 2;
            case "cooldown":return 3;
            case "disabled":return 4;
            case "quiet_mode":return 5;
            case "new_event":return 6;
            case "temporal_event":return 7;
            case "impact_pair":return 8;
            case "uncertain_ring":return 9;
            case "confirmed_alarm":return 10;
            case "confirmed_bell":return 11;
            case "visit_repeat":return 12;
            default:return 0;
        }
    }
    JSONObject export() throws JSONException {
        return new JSONObject().put("format","target-windows-v1").put("truncated",truncated)
            .put("doorbell_probe",new JSONObject().put("model",org.shengjing.core.DoorbellProbe.MODEL)
                .put("data",Base64.encodeToString(doorbellProbe.array(),0,doorbellProbe.position(),Base64.NO_WRAP)))
            .put("data",Base64.encodeToString(rows.array(),0,rows.position(),Base64.NO_WRAP));
    }
}
