package org.shengjing.phone;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.shengjing.core.EventHistory;
import org.shengjing.core.HouseholdHabits;
import org.shengjing.core.Policy;

/** App-private metadata only. Android backup is disabled in the manifest. */
final class LocalStore {
    private final SharedPreferences prefs;
    LocalStore(Context context) { prefs=context.getSharedPreferences("shengjing_local_v1",Context.MODE_PRIVATE); }
    org.shengjing.core.VisitPreferences visitPreferences() {
        try { return org.shengjing.core.VisitPreferences.decode(prefs.getString("visit_votes","")); }
        catch (ClassCastException damaged) {
            prefs.edit().remove("visit_votes").apply();
            return new org.shengjing.core.VisitPreferences();
        }
    }
    void saveVisitPreferences(org.shengjing.core.VisitAgent agent) {
        if (agent.hasMemory()) prefs.edit().putString("visit_votes",agent.memory()).apply();
        else prefs.edit().remove("visit_votes").apply();
    }
    org.shengjing.core.RoutineMemory routines() {
        try { return org.shengjing.core.RoutineMemory.decode(prefs.getString("home_routines","")); }
        catch (ClassCastException corrupt) {
            prefs.edit().remove("home_routines").apply();
            return new org.shengjing.core.RoutineMemory();
        }
    }
    void saveRoutines(org.shengjing.core.RoutineMemory memory) {
        if (memory.hasMemory()) prefs.edit().putString("home_routines",memory.encode()).apply();
        else prefs.edit().remove("home_routines").apply();
    }
    HouseholdHabits habits() {
        String encoded=null;
        try { encoded=prefs.getString("home_combinations",null); }
        catch (ClassCastException corrupt) { /* A damaged entry cannot grant consent. */ }
        HouseholdHabits result=HouseholdHabits.decode(encoded);
        if (!result.enabled() && prefs.contains("home_combinations"))
            prefs.edit().remove("home_combinations").apply();
        return result;
    }
    void saveHabits(HouseholdHabits habits) {
        if (habits.enabled()) prefs.edit().putString("home_combinations",habits.encode()).apply();
        else prefs.edit().remove("home_combinations").apply();
    }
    boolean visual(String key) { return prefs.getBoolean("display_"+key,false); }
    void profile(String key) {
        boolean combined="combined".equals(key);
        if(!combined && !"elder".equals(key) && !"hearing".equals(key) && !"standard".equals(key))
            throw new IllegalArgumentException("Unknown display profile");
        prefs.edit().putBoolean("display_elder",combined || "elder".equals(key))
                .putBoolean("display_hearing",combined || "hearing".equals(key)).apply();
    }
    void visual(String key,boolean on) { prefs.edit().putBoolean("display_"+key,on).apply(); }
    void restoreSettings(Policy policy) {
        policy.setTemporal(prefs.getBoolean("temporal",true));
        policy.setEnhanced(prefs.getBoolean("enhanced",true));
        policy.setExpectingVisitors(prefs.getBoolean("expecting_visitors",false));
        policy.setQuiet(prefs.getBoolean("quiet",false));
        try { policy.setScene(Policy.Scene.valueOf(prefs.getString("scene","HOME"))); }
        catch(IllegalArgumentException e) { policy.setScene(Policy.Scene.HOME); }
        for(Policy.Kind kind:Policy.Kind.values()) policy.setEnabled(kind,prefs.getBoolean("enabled_"+kind.name(),true));
        for (Policy.Scene scene : Policy.Scene.values()) {
            for (Policy.Kind kind : Policy.Kind.values()) {
                policy.setLessFrequent(scene, kind, prefs.getBoolean("extended_" + scene + "_" + kind, false));
            }
        }
    }
    void saveSettings(Policy policy) {
        saveSettings(policy,false);
    }
    void saveSettings(Policy policy,boolean temporaryPause) {
        SharedPreferences.Editor edit=prefs.edit().putBoolean("temporal",policy.isTemporal()).putBoolean("enhanced",policy.isEnhanced())
            .putBoolean("expecting_visitors",policy.isExpectingVisitors())
            .putBoolean("quiet",policy.isQuiet() && !temporaryPause).putString("scene",policy.getScene().name());
        for(Policy.Kind kind:Policy.Kind.values()) edit.putBoolean("enabled_"+kind.name(),policy.isEnabled(kind));
        edit.apply();
    }
    EventHistory loadHistory() {
        List<EventHistory.Entry> entries=new ArrayList<>();
        try {
            JSONArray data=new JSONArray(prefs.getString("history","[]"));
            for(int i=Math.max(0,data.length()-EventHistory.LIMIT);i<data.length();i++) {
                try {
                    JSONObject e=data.getJSONObject(i);
                    entries.add(new EventHistory.Entry(e.getLong("id"),e.getLong("time"),Policy.Kind.valueOf(e.getString("kind")),
                        Policy.Scene.valueOf(e.getString("scene")),(float)e.getDouble("score"),e.getBoolean("simulated"),
                        EventHistory.Delivery.valueOf(e.getString("delivery")),EventHistory.Feedback.valueOf(e.getString("feedback")),
                        e.optBoolean("uncertain_ring",false),EventHistory.Basis.restore(e.optString("basis", "")),
                        EventHistory.RingReview.restore(e.optString("ring_review",""))));
                } catch(JSONException | IllegalArgumentException ignored) { /* Skip invalid metadata, never log user records. */ }
            }
        } catch(JSONException ignored) { /* Recovery leaves settings intact. */ }
        return new EventHistory(prefs.getLong("sequence",0),entries);
    }
    long consideredThrough(Policy.Scene scene, Policy.Kind kind) {
        return prefs.getLong("considered_" + scene + "_" + kind, 0L);
    }
    boolean asked(String permission){return prefs.getBoolean("asked_"+permission,false);}
    void markAsked(String permission){prefs.edit().putBoolean("asked_"+permission,true).apply();}
    long watchConfirmedAt(){
        long latest=0;
        for(Policy.Kind k:Policy.Kind.values())latest=Math.max(latest,watchConfirmedAt(k));
        return latest;
    }
    long watchConfirmedAt(Policy.Kind kind){
        // Earlier versions could only confirm a knock.
        return prefs.getLong("watch_confirmed_"+kind.name(),kind==Policy.Kind.KNOCK?
                prefs.getLong("watch_confirmed_at",0):0);
    }
    WatchCheck.Result watch(Policy.Kind kind){
        try{
            String encoded=prefs.getString("watch_test_"+kind.name(),null);
            if(encoded==null){
                long time=watchConfirmedAt(kind);
                return time<=0?null:new WatchCheck.Result(time,"",WatchCheck.Answer.YES,
                    WatchCheck.Answer.UNKNOWN,WatchCheck.Answer.UNKNOWN);
            }
            JSONObject row=new JSONObject(encoded);
            return new WatchCheck.Result(row.getLong("at"),row.getString("route"),
                    WatchCheck.Answer.valueOf(row.getString("seen")),
                    WatchCheck.Answer.valueOf(row.getString("felt")),
                    WatchCheck.Answer.valueOf(row.getString("distinct")));
        }catch(JSONException | ClassCastException | IllegalArgumentException damaged){return null;}
    }
    void saveWatch(Policy.Kind kind,WatchCheck.Result result){
        JSONObject row=new JSONObject();
        try{
            row.put("at",result.time()).put("route",result.setting()).put("seen",result.seen().name())
                    .put("felt",result.felt().name()).put("distinct",result.distinct().name());
        }catch(JSONException impossible){throw new IllegalStateException(impossible);}
        SharedPreferences.Editor edit=prefs.edit();
        // Preserve old records from before per-kind checks without crediting all categories.
        if(!prefs.contains("watch_confirmed_KNOCK"))edit.putLong("watch_confirmed_KNOCK",watchConfirmedAt(Policy.Kind.KNOCK));
        edit.remove("watch_confirmed_at");
        edit.putString("watch_test_"+kind.name(),row.toString());
        edit.putLong("watch_confirmed_"+kind.name(),result.seen()==WatchCheck.Answer.YES?result.time():0);
        edit.apply();
    }
    void clearWatch(){
        SharedPreferences.Editor edit=prefs.edit().remove("watch_confirmed_at");
        for(Policy.Kind k:Policy.Kind.values())edit.remove("watch_confirmed_"+k.name()).remove("watch_test_"+k.name());
        edit.apply();
    }
    void recordChoice(Policy.Scene scene, Policy.Kind kind, boolean extended, long through) {
        prefs.edit().putBoolean("extended_" + scene + "_" + kind, extended)
            .putLong("considered_" + scene + "_" + kind, through).apply();
    }
    void saveHistory(EventHistory history) {
        JSONArray data=new JSONArray();
        for(EventHistory.Entry e:history.snapshot()) {
            try {
                data.put(new JSONObject().put("id",e.id).put("time",e.time).put("kind",e.kind.name()).put("scene",e.scene.name())
                    .put("basis",e.basis.name()).put("score",(double)e.score).put("simulated",e.simulated)
                    .put("uncertain_ring",e.uncertainRing).put("ring_review",e.review.name())
                    .put("delivery",e.delivery.name()).put("feedback",e.feedback.name()));
            } catch(JSONException e1) { throw new IllegalStateException("Invalid local metadata",e1); }
        }
        prefs.edit().putLong("sequence",history.sequence()).putString("history",data.toString()).apply();
    }
}
