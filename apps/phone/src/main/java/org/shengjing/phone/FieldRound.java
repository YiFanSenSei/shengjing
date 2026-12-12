package org.shengjing.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import java.util.Locale;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.shengjing.core.EventHistory;
import org.shengjing.core.Policy;

/** One local rehearsal. Detailed relative times are frozen only on an explicit finish. */
final class FieldRound {
    private final SharedPreferences prefs;
    private final String appVersion;
    private final App app;
    private int revisions, repeats, receivedWindows, reinforcedWindows;
    private JSONArray events=new JSONArray();
    private long start=-1;
    private int simulated;
    private boolean overflow;
    private JSONObject startConfig;
    private boolean configChanged;
    private volatile FieldWindows windows;
    FieldRound(Context context) {
        app = (App) context.getApplicationContext();
        prefs=context.getSharedPreferences("field_round",Context.MODE_PRIVATE);
        try { appVersion=context.getPackageManager().getPackageInfo(context.getPackageName(),0).versionName; }
        catch(android.content.pm.PackageManager.NameNotFoundException e){throw new IllegalStateException(e);}
    }
    boolean active(){return prefs.getBoolean("active",false);}
    boolean exists(){return prefs.contains("after");}
    void begin(EventHistory history, Policy policy){
        if(active())return;
        events=new JSONArray();start=SystemClock.elapsedRealtime();simulated=0;overflow=false;
        revisions = repeats = receivedWindows = reinforcedWindows = 0;
        startConfig=configuration(policy);configChanged=false;
        windows=new FieldWindows();
        prefs.edit().clear().putBoolean("active",true).putLong("after",history.sequence())
            .putString("round",UUID.randomUUID().toString().substring(0,8))
            .putString("scene",policy.getScene().title).putBoolean("enhanced",policy.isEnhanced()).apply();
    }
    private JSONObject configuration(Policy policy){
        JSONObject enabled=new JSONObject(), intervals=new JSONObject();
        try{
            for(Policy.Kind kind:Policy.Kind.values()){
                String label=kind.name().toLowerCase(Locale.ROOT);
                enabled.put(label,policy.isEnabled(kind));
                intervals.put(label,policy.cooldown(kind)/1000);
            }
            return new JSONObject().put("scene",policy.getScene().name().toLowerCase(Locale.ROOT))
                .put("temporal",policy.isTemporal()).put("enhanced",policy.isEnhanced()).put("paused",policy.isQuiet())
                .put("waiting", app.waitRemainingMs() > 0)
                .put("companion", app.companion.active())
                .put("personal", app.sounds.active())
                .put("features", app.featuresAvailable)
                .put("enabled",enabled).put("cooldown_s",intervals);
        }catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }
    void markChanged() {
        if (start >= 0) configChanged = true;
    }
    void settingsUpdated(Policy policy){
        if(start>=0 && !configChanged && !startConfig.toString().equals(configuration(policy).toString())){
            configChanged=true;
        }
    }
    void observeWatch(boolean seen){
        if(active())prefs.edit().putString("wrist",seen?"佩戴者报告看到了提醒":"佩戴者报告未看到提醒").apply();
    }
    String summary(EventHistory history){
        if(!exists())return "开启监听后开始一轮，随后可锁屏并触发真实声音。";
        if(!active())return prefs.getString("result","");
        int[] sounds=new int[Policy.Kind.values().length];
        int uncertain=0, requests=0, blocked=0, failed=0, feedback=0, simulated=0;
        long after=prefs.getLong("after",0);
        var entries=history.snapshot();
        for(EventHistory.Entry entry:entries){
            if(entry.id<=after)continue;
            if(entry.simulated){simulated++;continue;}
            if(entry.uncertainRing) uncertain++; else sounds[entry.kind.ordinal()]++;
            switch(entry.delivery){
                case REQUESTED: requests++;break;
                case BLOCKED: blocked++;break;
                case FAILED: failed++;break;
            }
            if(entry.feedback!=EventHistory.Feedback.PENDING)feedback++;
        }
        StringBuilder result=new StringBuilder("开始场景 · ").append(prefs.getString("scene",""));
        result.append("\n以下按独立事件的最终判断统计。补提醒 ").append(repeats)
                .append(" 次，静默修正 ").append(revisions).append(" 次，另记在导出文件中。");
        if (startConfig != null && (startConfig.optBoolean("companion") || receivedWindows > 0)) {
            result.append("\n本机接收有效辅助分数 ").append(receivedWindows)
                    .append(" 个窗口，其中提高声音分数 ").append(reinforcedWindows).append(" 个。");
        }
        if(configChanged)result.append("\n本轮中途调整过提醒设置，复盘时请按混合配置解读。");
        for(Policy.Kind kind:Policy.Kind.values())result.append("\n").append(kind.title).append("识别提醒：").append(sounds[kind.ordinal()]);
        return result+"\n铃声待确认："+uncertain+" 条\n真实提醒中，已请求通知 "+requests+" 条，系统阻止 "+blocked+" 条，发送失败 "+failed+" 条。"
            +"\n已反馈 "+feedback+" 条 · 另有模拟提醒 "+simulated+" 条"
            +"\n腕上观察："+prefs.getString("wrist","尚未填写")
            +(entries.size()==EventHistory.LIMIT && entries.get(0).id>after?"\n仅统计仍保留的最近 100 条记录。":"");
    }
    void record(EventHistory.Entry e, long at, org.shengjing.core.EventEngine.Type type) {
        if (start < 0) return;
        if (type == org.shengjing.core.EventEngine.Type.UPDATE) {
            // A silent correction must not retroactively turn the first alert into a hit.
            revisions++;
            return;
        }
        if (type == org.shengjing.core.EventEngine.Type.REPEAT) repeats++;
        record(e, at);
    }
    void record(EventHistory.Entry e,long at){
        if(start<0 || !active())return;
        if(e.simulated){simulated++;return;}
        if(events.length()>=EventHistory.LIMIT){overflow=true;return;}
        try{
            events.put(new JSONObject().put("n",events.length()+1).put("at_s",(at-start)/1000.0)
                .put("scene",e.scene.title)
                .put("label",e.uncertainRing ? "uncertain_ring" : e.kind.name().toLowerCase(Locale.ROOT))
                .put("delivery",e.delivery.name().toLowerCase(Locale.ROOT)));
        }catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }
    String roundCode(){return prefs.getString("round","");}
    boolean collectingWindows(){return windows!=null;}
    void recordCompanion(boolean reinforced) {
        if (windows == null) return;
        receivedWindows++;
        if (reinforced) reinforcedWindows++;
    }
    void recordWindow(long at,float[] scores,String[] reasons,byte probe){
        if (windows == null) return;
        if (app.sessionReport.windows == 1 && !startConfig.optBoolean("features") && app.featuresAvailable) {
            try { startConfig.put("features", true); }
            catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        }
        if (startConfig.optBoolean("waiting") != (app.waitRemainingMs() > 0)
                || startConfig.optBoolean("companion") != app.companion.active()
                || startConfig.optBoolean("features") != app.featuresAvailable) markChanged();
        windows.add(at-start,scores,reasons,probe);
    }
    String progress(){
        return active() && start>=0?"场次 "+roundCode()+" · 已开始 "+(SystemClock.elapsedRealtime()-start)/1000+" 秒":"";
    }
    String exportJson(){return prefs.getString("export",null);}
    void complete(EventHistory history){
        if(!active())return;
        long duration=SystemClock.elapsedRealtime()-start;
        SharedPreferences.Editor edit=prefs.edit();
        if(start>=0 && duration>0 && !overflow){
            try{
                JSONObject data=new JSONObject().put("schema","shengjing.phone.v1")
                    .put("round",roundCode()).put("duration_s",duration/1000.0)
                    .put("scene_at_start",prefs.getString("scene","")).put("simulated_excluded",simulated)
                    .put("enhanced_at_start",prefs.getBoolean("enhanced",false))
                    .put("configuration_at_start",startConfig).put("configuration_changed",configChanged)
                    .put("silent_updates", revisions).put("follow_ups", repeats)
                    .put("companion_received", receivedWindows).put("companion_reinforced", reinforcedWindows)
                    .put("windows",windows.export())
                    .put("app_version",appVersion)
                    .put("phone",events);
                edit.putString("export",data.toString(2));
            }catch(JSONException impossible){throw new IllegalStateException(impossible);}
        }
        close(history,"本轮已结束"+(overflow?" · 真实提醒超过 100 条，无法导出完整明细":""),edit);
    }
    private void close(EventHistory history,String reason,SharedPreferences.Editor edit){
        edit.putString("result",reason+"\n"+summary(history)).putBoolean("active",false).apply();
        start=-1;events=new JSONArray();windows=null;
    }
    void finish(EventHistory history,String reason){
        if(active())close(history,reason,prefs.edit());
    }
    void clear(){prefs.edit().clear().apply();start=-1;events=new JSONArray();windows=null;}
}
