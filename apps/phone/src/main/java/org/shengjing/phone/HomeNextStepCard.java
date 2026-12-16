package org.shengjing.phone;

import android.widget.LinearLayout;
import java.util.Arrays;
import org.shengjing.core.HomeAgent;
import org.shengjing.core.HomeAgent.NextStep;
import org.shengjing.core.HomePractice;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent.Mode;

/** Render a decision from the current agent. This component cannot change a live task. */
final class HomeNextStepCard {
    private HomeNextStepCard() {}

    /** Both live entry points honor the same listening and notification settings. */
    static boolean canOffer(App app,NextStep step) {
        if (step==null || !app.activeIssue().isEmpty()) return false;
        if (step.extendsTime()) return true;
        // A quiet handoff would do nothing if the user already disabled every follow-up.
        var scene=app.policy.getScene();
        for (Kind k:new Kind[]{Kind.KNOCK,Kind.DOORBELL})
            if (app.policy.isEnabled(k) && !app.policy.isLessFrequent(scene,k) &&
                    Alerts.available(app,Alerts.channel(k,scene))) return true;
        return false;
    }

    static String question(NextStep step) {
        return step.extendsTime() ? "多留 "+step.extraMinutes+" 分钟核对？" : "剩下的来访也只提醒一次？";
    }

    static String effect(NextStep step) {
        String subject="「"+HomeAgent.title(step.task.goal())+"」";
        return step.extendsTime() ?
                "只把"+subject+"从原定结束时间延长 "+step.extraMinutes+" 分钟。提醒仍需你核对。其他任务和下次的时长不变。" :
                "只将"+subject+"改为同一次来访只提醒一次。结束时间和已记住的习惯不变。";
    }

    static void render(HomeActivity page,LinearLayout parent,NextStep step,boolean undo,
                       Runnable proceed,Runnable decline) {
        LinearLayout box=page.card(parent);
        box.setBackground(new Glass.Surface(page,Glass.ACCENT,page.night?16:21));
        if (undo) {
            String subject="「"+HomeAgent.title(step.task.goal())+"」";
            AssistantUi.labelled(page,page.heading(box,subject+(step.extendsTime() ?
                    "已延长 "+step.extraMinutes+" 分钟" : "这轮只提醒一次"),20),R.drawable.ic_helper_check);
            page.text(box,step.extendsTime() ? "原定时间到期前可撤销。新提醒或任务变化会结束撤销。" :
                    "一分钟内可撤销。新提醒或任务变化会结束撤销。",16);
            page.button(box,"撤销这次调整",proceed);
            return;
        }
        AssistantUi.labelled(page,page.heading(box,question(step),20),R.drawable.ic_helper_spark);
        page.text(box,step.reason,17);
        page.primary(page.button(box,step.extendsTime() ? "核对延长时间" : "核对提醒方式",proceed));
        AssistantUi.quiet(page,page.button(box,step.extendsTime() ? "这轮不再建议延长" : "这轮保留原提醒方式",decline));
    }

    /** Run the same event pipeline as a live reminder with an isolated practice household. */
    static boolean practice(HomePractice demo) {
        if (demo.now()!=0 || !demo.home.tasks().isEmpty()) return false;
        for (int i=0;i<3;i++) demo.memory.learn(Goal.FAMILY,10,false);
        if (!demo.start(Arrays.asList(new Item(Goal.FAMILY,2,true,Mode.ONCE),
                new Item(Goal.DELIVERY,20,true,Mode.RECHECK)))) return false;
        demo.advanceMinute();
        demo.hear(Kind.KNOCK);
        return true;
    }
}
