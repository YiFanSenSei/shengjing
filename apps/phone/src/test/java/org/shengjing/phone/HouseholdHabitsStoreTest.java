package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.shengjing.core.HomeAgent.Plan;
import org.shengjing.core.HomePractice;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.HouseholdHabits;
import org.shengjing.core.Policy;
import org.shengjing.core.RoutineMemory;
import org.shengjing.core.VisitIntent.Mode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class HouseholdHabitsStoreTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private final SharedPreferences prefs=app.getSharedPreferences("shengjing_local_v1",Context.MODE_PRIVATE);
    private final LocalStore store=new LocalStore(app);
    private static final String KEY="home_combinations";

    private static Plan confirmed(int minutes) {
        HomePractice fixture=new HomePractice();
        Plan plan=fixture.home.draft(Arrays.asList(
                new Item(Goal.FAMILY,minutes,true,Mode.RECHECK),new Item(Goal.CLOCK,15,true,Mode.AUTO)));
        assertTrue(fixture.home.start(plan,fixture.now()));
        return plan;
    }

    @Test public void upgradeDoesNotConvertEarlierTaskChoicesIntoConsent() {
        RoutineMemory older=new RoutineMemory();
        for (int i=0;i<3;i++) older.learn(Goal.FAMILY,25,true);
        store.saveRoutines(older);
        HouseholdHabits h=store.habits();
        assertFalse(h.enabled());
        assertFalse(h.record(confirmed(25)));
        assertFalse(prefs.contains(KEY));
        h.setEnabled(true);
        store.saveHabits(h);
        assertTrue(new LocalStore(app).habits().enabled());
        assertEquals(0,store.habits().count());
        h.record(confirmed(10));
        store.saveHabits(h);
        h.setEnabled(false);
        store.saveHabits(h);
        assertFalse(prefs.contains(KEY));
        assertFalse(new LocalStore(app).habits().enabled());
        assertEquals(older.encode(),store.routines().encode());
    }

    @Test public void distinctInstancesOnlyShareSavedCombinationsAndUndoSurvivesRestart() {
        HouseholdHabits h=store.habits();
        h.setEnabled(true);
        for (int i=0;i<3;i++) h.record(confirmed(20));
        assertFalse(store.habits().enabled());
        store.saveHabits(h);
        String saved=prefs.getString(KEY,"");
        assertTrue(saved.matches("hh1(?:[.][0-9a-f]{10}){3}[.][0-9a-f]{1,8}"));
        HouseholdHabits restored=new LocalStore(app).habits();
        assertEquals(h.encode(),restored.encode());
        assertNotNull(restored.suggest(new HomePractice().home));
        assertTrue(restored.undo());
        assertEquals(3,store.habits().count());
        store.saveHabits(restored);
        assertEquals(2,new LocalStore(app).habits().count());
        assertNull(store.habits().suggest(new HomePractice().home));
        restored.clear();
        store.saveHabits(restored);
        assertEquals(0,store.habits().count());
        assertTrue(store.habits().enabled());
    }

    @Test public void malformedOrWrongTypeEntriesArePurgedAndDoNotOptIn() {
        prefs.edit().putBoolean(KEY,true).apply();
        assertFalse(store.habits().enabled());
        assertFalse(prefs.contains(KEY));
        prefs.edit().putString(KEY,"unknown-schema").apply();
        assertFalse(store.habits().enabled());
        assertFalse(prefs.contains(KEY));
        assertFalse(store.habits().hasMemory());
    }

    private Plan manualPlan() {
        return app.home.draft(Arrays.asList(
                new Item(Goal.FAMILY,20,true,Mode.AUTO),new Item(Goal.CLOCK,15,true,Mode.AUTO)));
    }

    @Test public void realCoordinatorLearnsOnlyExplicitSuccessfulHomeStarts() {
        app.habits.setEnabled(true);
        store.saveHabits(app.habits);
        assertFalse(app.startHome(manualPlan(),true));
        assertEquals(0,store.habits().count());
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.begin(now);
        app.sessionReport.completedWindow(now);
        app.policy.setScene(Policy.Scene.STUDY);
        assertTrue(app.startHome(manualPlan(),true));
        for (var task:app.home.tasks()) app.stopHome(task.id);
        assertEquals(0,store.habits().count());
        app.policy.setScene(Policy.Scene.HOME);
        for (int n=1;n<=3;n++) {
            Plan plan=manualPlan();
            assertTrue(app.startHome(plan,true));
            assertFalse(app.startHome(plan,true));
            for (var task:app.home.tasks()) app.stopHome(task.id);
            assertEquals(n,store.habits().count());
        }
        HouseholdHabits.Suggestion suggestion=app.habits.suggest(app.home);
        assertNotNull(suggestion);
        assertTrue(app.startHome(suggestion.plan,false));
        assertEquals(3,app.habits.count());
        assertEquals(3,store.habits().count());
        app.clearHistory();
        assertFalse(app.habits.hasMemory());
        assertFalse(new LocalStore(app).habits().hasMemory());
    }
}
