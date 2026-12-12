package org.shengjing.phone;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import org.shengjing.core.EventHistory;
import org.shengjing.core.Policy;

/** A fixed, bounded set of optional Android channels. Never recreate a muted channel. */
final class TouchSignals {
    private static final String PREFS="shengjing_touch_v1", SELECTION="distinct";
    enum Signal {
        KNOCK(Policy.Kind.KNOCK, new long[]{0,180,100,180}, new long[]{0,160,210,160,210,160}),
        DOORBELL(Policy.Kind.DOORBELL, new long[]{0,400,150,200}, new long[]{0,160,230,600}),
        ALARM(Policy.Kind.ALARM, new long[]{0,500,200,500}, new long[]{0,520,270,520,270,520}),
        BOTH(null, null, new long[]{0,450,180,150,180,150,180,450});

        final Policy.Kind kind;
        final String title;
        private final long[] original, distinct;
        Signal(Policy.Kind kind,long[] original,long[] distinct) {
            this.kind=kind;
            title=kind==null?"门口和闹钟":kind.title;
            this.original=original;this.distinct=distinct;
        }
        long[] pattern(boolean expanded) {
            return (expanded || original==null ? distinct : original).clone();
        }
        String channel(){return "touch_v1_"+name();}
    }

    static EnumSet<Signal> selected(Context context) {
        EnumSet<Signal> result=EnumSet.noneOf(Signal.class);
        try {
            Set<String> saved=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
                    .getStringSet(SELECTION,java.util.Collections.emptySet());
            for(Signal s:Signal.values())if(saved.contains(s.name()))result.add(s);
        } catch(ClassCastException invalid) { /* A corrupt preference grants no opt-in. */ }
        return result;
    }

    static boolean save(Context c,EnumSet<Signal> selected) {
        NotificationManager manager=c.getSystemService(NotificationManager.class);
        Set<String> ids=new HashSet<>();
        try {
            for(Signal signal:selected){
                if(manager.getNotificationChannel(signal.channel())==null) {
                    NotificationChannel extra=new NotificationChannel(signal.channel(),
                            "分明节奏 · "+signal.title,NotificationManager.IMPORTANCE_HIGH);
                    extra.setSound(null,null);
                    extra.setVibrationPattern(signal.pattern(true));
                    extra.enableVibration(true);
                    manager.createNotificationChannel(extra);
                }
                if(manager.getNotificationChannel(signal.channel())==null)return false;
                ids.add(signal.name());
            }
            c.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putStringSet(SELECTION,ids).apply();
            return true;
        } catch(RuntimeException unavailable){return false;}
    }

    private static boolean mayVibrate(NotificationChannel channel) {
        return channel!=null && channel.shouldVibrate() && channel.getImportance()>=NotificationManager.IMPORTANCE_DEFAULT;
    }

    // A low-priority, silenced, or user-customized base channel keeps control of delivery.
    private static boolean canSwitch(NotificationChannel channel) {
        return mayVibrate(channel) && channel.getImportance()==NotificationManager.IMPORTANCE_HIGH
                && channel.getSound()==null;
    }
    static String resolve(Context c,String base) {
        for(Signal signal:selected(c)){
            if(signal.kind==null || !signal.kind.name().equals(base))continue;
            NotificationManager manager=c.getSystemService(NotificationManager.class);
            if(canSwitch(manager.getNotificationChannel(base)))return signal.channel();
        }
        return base;
    }

    static boolean pair(Policy.Alert current,EventHistory.Entry previous,long now) {
        return previous!=null && !current.simulated && !current.uncertainRing && current.scene==Policy.Scene.HOME
                && !previous.simulated && !previous.uncertainRing && previous.scene==Policy.Scene.HOME
                && previous.delivery==EventHistory.Delivery.REQUESTED && previous.feedback==EventHistory.Feedback.PENDING
                && now>=previous.time && now-previous.time<=15000
                && (current.kind==Policy.Kind.ALARM)!=(previous.kind==Policy.Kind.ALARM);
    }
    static boolean canCombine(App app,String resolved,EventHistory.Entry previous) {
        NotificationManager manager=app.getSystemService(NotificationManager.class);
        return !app.policy.isQuiet() && app.policy.isEnabled(previous.kind)
                && selected(app).contains(Signal.BOTH)
                && canSwitch(manager.getNotificationChannel(resolve(app,previous.kind.name())))
                && canSwitch(manager.getNotificationChannel(resolved))
                && canSwitch(manager.getNotificationChannel(Signal.BOTH.channel()));
    }

    // Preview is a single, user-requested pulse sequence. Real events only use NotificationManager.
    @SuppressWarnings("deprecation")
    static boolean preview(App app,Signal signal,boolean expanded) {
        try {
            NotificationManager manager=app.getSystemService(NotificationManager.class);
            AudioManager audio=app.getSystemService(AudioManager.class);
            if(app.policy.isQuiet() || audio.getRingerMode()==AudioManager.RINGER_MODE_SILENT
                    || manager.getCurrentInterruptionFilter()!=NotificationManager.INTERRUPTION_FILTER_ALL)return false;
            for(Policy.Kind kind:Policy.Kind.values()){
                if(signal.kind!=null && signal.kind!=kind)continue;
                String base=kind.name();
                if(!app.policy.isEnabled(kind) || !Alerts.available(app,base)
                        || !mayVibrate(manager.getNotificationChannel(base))
                        || !mayVibrate(manager.getNotificationChannel(resolve(app,base))))return false;
            }
            NotificationChannel custom=manager.getNotificationChannel(signal.channel());
            if(expanded && custom!=null && !mayVibrate(custom))return false;
            Vibrator vibrator=app.getSystemService(Vibrator.class);
            if(vibrator==null || !vibrator.hasVibrator())return false;
            AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build();
            vibrator.vibrate(VibrationEffect.createWaveform(signal.pattern(expanded),-1),attrs);
            return true;
        } catch(RuntimeException unavailable){return false;}
    }
}
