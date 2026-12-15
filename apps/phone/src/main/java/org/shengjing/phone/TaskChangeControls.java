package org.shengjing.phone;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.LongSupplier;
import org.shengjing.core.HomeAgent;
import org.shengjing.core.HomeAgent.Task;
import org.shengjing.core.HomeRequest;
import org.shengjing.core.HomeRequest.TimeQuestion;
import org.shengjing.core.TaskFollowUp;

/** Local clarification UI. Capture a task generation at the first keystroke, never the raw sentence. */
final class TaskChangeControls {
    private final HomeActivity page;
    private final HomeAgent agent;
    private final LinearLayout choices;
    private final TextView notice;
    private final LongSupplier clock;
    private long revision=-1;
    private TaskFollowUp pending;
    private Task selected;
    private TimeQuestion duration;

    TaskChangeControls(HomeActivity page,HomeAgent agent,LinearLayout parent,TextView notice,LongSupplier clock) {
        this.page=page;
        this.agent=agent;
        this.notice=notice;
        this.clock=clock;
        choices=new LinearLayout(page);
        choices.setOrientation(LinearLayout.VERTICAL);
        choices.setVisibility(View.GONE);
        parent.addView(choices,new LinearLayout.LayoutParams(-1,-2));
    }

    private void clear() {
        pending=null;
        selected=null;
        duration=null;
        choices.removeAllViews();
        choices.setVisibility(View.GONE);
    }

    void typed(boolean empty) {
        clear();
        if (empty) revision=-1;
        else if (revision<0) revision=agent.revision();
    }

    private void report(String message) {
        page.show(notice,message);
        notice.setVisibility(View.VISIBLE);
    }

    private boolean current() {
        if (agent.tick(clock.getAsLong()) && agent.revision()==revision) return true;
        clear();
        revision=agent.revision();
        report("输入期间任务或提醒已有变化。请检查当前任务，再核对这句话。");
        return false;
    }

    boolean handle(String text) {
        clear();
        if (revision>=0 && !current()) return true;
        TaskFollowUp change=TaskFollowUp.parse(agent,text);
        if (change==null) {
            TimeQuestion question=HomeRequest.timeQuestion(text,agent.activeGoals());
            if (question==null || agent.draft(question.assign(true,true))==null) return false;
            duration=question;
            report(question.minutes+" 分钟是给哪一项的？另一项会按习惯或默认时长建议，下一步还能修改。");
            page.button(choices,"只给「"+HomeAgent.title(question.first)+"」",()->assign(question,true,false));
            page.button(choices,"只给「"+HomeAgent.title(question.second)+"」",()->assign(question,false,true));
            page.button(choices,"两项都是 "+question.minutes+" 分钟",()->assign(question,true,true));
            choices.setVisibility(View.VISIBLE);
            return true;
        }
        if (change.candidates.isEmpty()) { report(change.hint);return true; }
        pending=change;
        if (change.candidates.size()==1) {
            choose(change,change.candidates.get(0));
        } else {
            report(change.hint+"\n"+change.describe()+"。只在本机处理。");
            for (Task task:change.candidates) {
                page.button(choices,"选择 · "+HomeAgent.title(task.goal()),()->choose(change,task));
            }
            choices.setVisibility(View.VISIBLE);
        }
        return true;
    }

    private void assign(TimeQuestion question,boolean first,boolean second) {
        if (question!=duration || !current()) return;
        clear();
        page.prepare(question.assign(first,second),notice,null);
    }

    private void choose(TaskFollowUp change,Task task) {
        if (change!=pending || selected!=null || !current()) return;
        selected=task;
        if (change.needsTime()) {
            choices.removeAllViews();
            long now=clock.getAsLong();
            for (int minutes:new int[]{1,5,10,20}) {
                HomeAgent.Adjustment option=change.preview(agent,task,now,minutes);
                if (option==null) continue;
                page.button(choices,(option.deltaMinutes>0 ? "延长 " : "缩短 ")+minutes+" 分钟",
                        ()->preview(change,task,minutes));
            }
            if (choices.getChildCount()>0) {
                report("「"+HomeAgent.title(task.goal())+"」"+change.describe()+"。从原结束时间计算，下一步再确认。");
                choices.setVisibility(View.VISIBLE);
                return;
            }
        }
        preview(change,task,0);
    }

    private void preview(TaskFollowUp change,Task task,int minutes) {
        if (change!=pending || task!=selected || !current()) return;
        HomeAgent.Adjustment preview=change.preview(agent,task,clock.getAsLong(),minutes);
        clear();
        if (preview==null) {
            report("没有可用的调整。请检查是否已是该提醒方式，或是否超出总时长 1 至 120 分钟。");
            return;
        }
        page.openAdjustment(agent,preview);
    }
}
