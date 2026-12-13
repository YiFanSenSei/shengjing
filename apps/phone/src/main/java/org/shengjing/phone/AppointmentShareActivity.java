package org.shengjing.phone;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.os.Bundle;
import java.time.LocalDate;
import org.shengjing.core.AppointmentText;
import org.shengjing.core.AppointmentText.Draft;

/** The only exported appointment component. Untrusted input never becomes a stored intent. */
public final class AppointmentShareActivity extends Activity {
    static Draft extract(Intent inbound,LocalDate day){
        try{
            if(inbound==null || !Intent.ACTION_SEND.equals(inbound.getAction()) ||
                    !"text/plain".equalsIgnoreCase(inbound.getType()) || inbound.getData()!=null ||
                    inbound.hasExtra(Intent.EXTRA_STREAM) || inbound.hasExtra(Intent.EXTRA_HTML_TEXT))return null;
            ClipData clip=inbound.getClipData();
            if(clip!=null){
                if(clip.getItemCount()!=1)return null;
                ClipData.Item item=clip.getItemAt(0);
                if(item.getIntent()!=null || item.getUri()!=null || item.getHtmlText()!=null)return null;
            }
            CharSequence value=inbound.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if(value==null && clip!=null)value=clip.getItemAt(0).getText();
            if(value==null || value.length()>AppointmentText.LIMIT)return null;
            return AppointmentText.parse(value.toString(),day);
        }catch(RuntimeException invalid){
            // No logs or exception text, including from a malformed parcel.
            return null;
        }
    }
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        Intent incoming=getIntent();
        setIntent(new Intent());
        if(state==null && incoming!=null && Intent.ACTION_SEND.equals(incoming.getAction())){
            Draft draft=extract(incoming,LocalDate.now());
            Intent local=new Intent(this,AppointmentActivity.class)
                    .setAction(AppointmentActivity.REVIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if(draft!=null){
                local.putExtra("kind",draft.kind()==null?"":draft.kind().name());
                local.putExtra("date",draft.day()==null?"":draft.day().toString());
                local.putExtra("clock",draft.time()==null?"":draft.time().toString());
                local.putExtra("shift",draft.delta());
                local.putExtra("change",draft.change());
            }
            startActivity(local);
        }
        finish();
    }
}
