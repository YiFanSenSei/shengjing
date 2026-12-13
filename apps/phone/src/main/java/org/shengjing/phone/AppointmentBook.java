package org.shengjing.phone;

import android.content.Context;
import android.content.SharedPreferences;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import org.shengjing.core.AppointmentText;
import org.shengjing.core.AppointmentText.Kind;

/** Bounded, private appointments. Saved entries contain no message or sender identifiers. */
final class AppointmentBook {
    static final int LIMIT=8;
    static final long WINDOW=30*60_000L;
    private static final String FILE="arrival_times_v1",KEY="rows";
    enum State { PENDING, REQUESTED, BLOCKED }
    record Entry(Kind kind,long at,State state) {
        long end(){return at+WINDOW;}
        boolean due(long now){return at<=now && now<end();}
    }
    private final Context app;
    private final SharedPreferences prefs;
    AppointmentBook(Context context){
        app=context.getApplicationContext();
        prefs=app.getSharedPreferences(FILE,Context.MODE_PRIVATE);
    }
    List<Entry> read(){
        List<Entry> rows=new ArrayList<>();
        try{
            String stored=prefs.getString(KEY,"");
            if(stored==null || stored.length()>512)return rows;
            for(String row:stored.split(";")){
                if(rows.size()>=LIMIT)break;
                String[] fields=row.split(",");
                if(fields.length!=3)continue;
                try{
                    long at=Long.parseLong(fields[1]);
                    if(at<=0 || at>253402300799999L || at%60000!=0)continue;
                    Entry e=new Entry(Kind.valueOf(fields[0]),at,State.valueOf(fields[2]));
                    if(!duplicate(rows,e.kind,at))rows.add(e);
                }catch(IllegalArgumentException bad){ /* Skip only the malformed local entry. */ }
            }
        }catch(ClassCastException damaged){return rows;}
        rows.sort(Comparator.comparingLong(Entry::at));
        return rows;
    }

    static boolean duplicate(List<Entry> rows,Kind kind,long at){
        for(Entry x:rows)if(x.kind==kind && x.at==at)return true;
        return false;
    }

    // Main thread only. Recheck a whole displayed snapshot before replacing one
    // row so another open activity or fired reminder cannot be silently overwritten.
    boolean save(List<Entry> snapshot,Entry old,Kind kind,long at,ZoneId reviewedZone,long now){
        List<Entry> rows=read();
        if(!ZoneId.systemDefault().equals(reviewedZone) || kind==null || !rows.equals(snapshot) ||
                !AppointmentText.future(now,at) || duplicate(rows,kind,at))return false;
        if(old!=null && (old.kind!=kind || old.end()<=now || !rows.remove(old)))return false;
        if(rows.size()>=LIMIT)return false;
        rows.add(new Entry(kind,at,State.PENDING));
        if(!write(rows))return false;
        AppointmentReceiver.restore(app);
        return true;
    }
    boolean remove(Entry entry){
        List<Entry> rows=read();
        if(!rows.remove(entry) || !write(rows))return false;
        AppointmentReceiver.restore(app);
        return true;
    }

    boolean write(List<Entry> rows){
        StringBuilder out=new StringBuilder();
        for(Entry e:rows)out.append(e.kind.name()).append(',').append(e.at)
                .append(',').append(e.state.name()).append(';');
        // Complete the tiny state transition before scheduling or returning from a receiver.
        SharedPreferences.Editor edit=prefs.edit();
        if(rows.isEmpty())edit.remove(KEY);else edit.putString(KEY,out.toString());
        return edit.commit();
    }
}
