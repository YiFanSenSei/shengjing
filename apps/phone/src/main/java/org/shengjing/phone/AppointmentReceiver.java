package org.shengjing.phone;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.List;
import org.shengjing.phone.AppointmentBook.Entry;
import org.shengjing.phone.AppointmentBook.State;

/** A single inexact wakeup, never a recorder or a command to start a household task. */
public final class AppointmentReceiver extends BroadcastReceiver {
    static final String CHANNEL="visit_schedule";
    private static final int ID=26073;
    private static final String WAKE="org.shengjing.phone.REVIEW_ARRIVALS";
    private static boolean scheduleFailed;
    static boolean scheduleFailed(){return scheduleFailed;}

    @Override public void onReceive(Context context,Intent intent){
        if(intent==null)return;
        String action=intent.getAction();
        if(WAKE.equals(action) || Intent.ACTION_BOOT_COMPLETED.equals(action) ||
           Intent.ACTION_MY_PACKAGE_REPLACED.equals(action) || Intent.ACTION_TIME_CHANGED.equals(action) ||
           Intent.ACTION_TIMEZONE_CHANGED.equals(action))restore(context);
    }

    static boolean enabled(Context context){
        try{
            if(Build.VERSION.SDK_INT>=33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    !=PackageManager.PERMISSION_GRANTED)return false;
            NotificationManager nm=context.getSystemService(NotificationManager.class);
            NotificationChannel ch=nm.getNotificationChannel(CHANNEL);
            return nm.areNotificationsEnabled() && (ch==null || ch.getImportance()!=NotificationManager.IMPORTANCE_NONE);
        }catch(RuntimeException unavailable){return false;}
    }

    private static boolean send(Context context,long lifetime){
        if(!enabled(context))return false;
        try{
            NotificationManager manager=context.getSystemService(NotificationManager.class);
            NotificationChannel channel=new NotificationChannel(CHANNEL,"来访预约到时",NotificationManager.IMPORTANCE_DEFAULT);
            channel.setSound(null,null);
            channel.enableVibration(true);
            manager.createNotificationChannel(channel);
            if(!enabled(context))return false;
            PendingIntent open=PendingIntent.getActivity(context,ID,new Intent(context,AppointmentActivity.class),
                    PendingIntent.FLAG_IMMUTABLE);
            Notification n=new Notification.Builder(context,CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("来访预约到时了").setContentText("点此核对安排，自行决定是否开启监听。")
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true)
                    .setTimeoutAfter(lifetime).setContentIntent(open).build();
            manager.notify(CHANNEL,ID,n);
            return true;
        }catch(RuntimeException blocked){return false;}
    }

    static void restore(Context context){ reconcile(context,System.currentTimeMillis()); }

    // Startup, time change, alarm and foreground refresh all use the same idempotent path.
    static void reconcile(Context context,long now){
        AppointmentBook book=new AppointmentBook(context);
        List<Entry> rows=book.read();
        boolean changed=rows.removeIf(entry->entry.end()<=now);
        long first=Long.MAX_VALUE,lastDue=-1;
        for(Entry e:rows){
            if(e.due(now) && e.state()==State.PENDING)lastDue=Math.max(lastDue,e.end());
            else if(e.state()==State.PENDING)first=Math.min(first,e.at());
            if(e.state()!=State.PENDING)first=Math.min(first,e.end());
        }
        if(lastDue>now){
            State status=send(context,lastDue-now)?State.REQUESTED:State.BLOCKED;
            for(int i=0;i<rows.size();i++){
                Entry e=rows.get(i);
                if(e.due(now) && e.state()==State.PENDING){
                    rows.set(i,new Entry(e.kind(),e.at(),status));
                    first=Math.min(first,e.end());
                    changed=true;
                }
            }
        }
        if(changed && !book.write(rows)){scheduleFailed=true;return;}
        boolean outstanding=false;
        for(Entry e:rows)if(e.state()==State.REQUESTED && e.due(now))outstanding=true;
        if(!outstanding){
            try{context.getSystemService(NotificationManager.class).cancel(CHANNEL,ID);}
            catch(RuntimeException ignored){/* Expiry is also attached to the notification. */}
        }
        try{
            Intent intent=new Intent(context,AppointmentReceiver.class).setAction(WAKE);
            AlarmManager alarms=context.getSystemService(AlarmManager.class);
            if(first==Long.MAX_VALUE){
                PendingIntent old=PendingIntent.getBroadcast(context,ID,intent,
                        PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_NO_CREATE);
                if(old!=null)alarms.cancel(old);
            }else{
                PendingIntent wake=PendingIntent.getBroadcast(context,ID,intent,PendingIntent.FLAG_IMMUTABLE);
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,first,wake);
            }
            scheduleFailed=false;
        }catch(RuntimeException blocked){scheduleFailed=!rows.isEmpty();}
    }
}
