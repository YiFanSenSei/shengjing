package org.shengjing.phone;

import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import org.shengjing.core.HomeAgent;
import org.shengjing.core.HomeAgent.Adjustment;
import org.shengjing.core.HomeAgent.Task;
import org.shengjing.core.VisitIntent.Mode;

/** Edits a single fixed deadline. Nothing changes until the user accepts the preview. */
final class TaskAdjustmentPanel {
    private final HomeActivity page;
    private final Task task;
    private final HomeAgent owner;
    private final LongSupplier clock;
    private final long revision, opened;
    private TextView summary;
    private Button accept;
    private Adjustment proposal;
    private int delta;
    private Mode mode;
    private final List<Button> choices=new ArrayList<>();

    TaskAdjustmentPanel(HomeActivity page,HomeAgent owner,Task task,LongSupplier clock) {
        this.page=page;
        this.task=task;
        this.owner=owner;
        this.clock=clock;
        revision=owner.revision();
        opened=clock.getAsLong();
        mode=task.mode();
    }

    TaskAdjustmentPanel(HomeActivity page,HomeAgent owner,Adjustment change,LongSupplier clock) {
        this(page,owner,change.task,clock);
        delta=change.deltaMinutes;
        mode=change.mode;
        proposal=change;
    }

    boolean current(HomeAgent agent,long now) {
        return agent==owner && owner.revision()==revision && task.active() &&
                now>=opened && now-opened<60_000 && now<task.endsAt();
    }

    void render(LinearLayout parent) {
        choices.clear();
        LinearLayout top=page.card(parent);
        top.setBackground(new Glass.Surface(page,Glass.ACCENT,page.night?16:21));
        AssistantUi.labelled(page,page.heading(top,"调整 · "+HomeAgent.title(task.goal()),22),
                AssistantUi.icon(task.goal()));
        summary=page.text(top,"",18);
        summary.setTextColor(page.INK);
        summary.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        accept=page.button(top,"确认调整",()->page.finishAdjustment(this,proposal));
        page.primary(accept);
        AssistantUi.quiet(page,page.button(top,"保持原样",()->page.finishAdjustment(this,null)));
        LinearLayout duration=page.card(parent);
        page.heading(duration,"相对原结束时间",20);
        page.text(duration,"每次选择都从原时间计算，不会叠加。总时长最多 120 分钟。",16);
        for (int minutes:new int[]{-10,-5,5,10,0}) {
            if (minutes!=0 && (task.totalMinutes()+minutes>120 || task.remaining(clock.getAsLong())+minutes<=0))
                continue;
            String label=minutes==0 ? "保留原时间" : (minutes>0 ? "延长 " : "缩短 ")+Math.abs(minutes)+" 分钟";
            choice(page.button(duration,label,()->select(minutes,mode)),minutes);
        }
        if (!task.clock()) {
            LinearLayout policy=page.card(parent);
            page.heading(policy,"这次来访如何提醒",20);
            for (Mode m:new Mode[]{Mode.AUTO,Mode.ONCE,Mode.RECHECK})
                choice(page.button(policy,HomeAgent.policy(m),()->select(delta,m)),m);
        }
        markSelection();
        update(clock.getAsLong());
    }

    private void choice(Button button,Object value) {
        button.setTag(value);
        choices.add(button);
    }

    private void markSelection() {
        for (Button button:choices) {
            Object value=button.getTag();
            boolean selected=value instanceof Integer minutes ? minutes==delta : value==mode;
            button.setSelected(selected);
            button.setCompoundDrawablePadding(page.dp(8));
            button.setCompoundDrawablesRelativeWithIntrinsicBounds(selected?R.drawable.ic_helper_check:0,0,0,0);
            button.setBackground(Glass.control(page,selected?Glass.CONTROL:Glass.ROW,16));
        }
    }

    private void select(int minutes,Mode selected) {
        long now=clock.getAsLong();
        if (!current(owner,now)) { page.refresh();return; }
        delta=minutes;
        mode=selected;
        proposal=owner.adjust(task,delta,mode,now);
        if (!current(owner,now)) { page.refresh();return; }
        update(now);
        markSelection();
        if (page.motionEnabled()) page.scroller.smoothScrollTo(0,0);
        else page.scroller.scrollTo(0,0);
    }

    void update(long now) {
        if (summary==null) return;
        boolean changed=proposal!=null && proposal.endsAt>now;
        String line="当前还剩 "+task.remaining(now)+" 分钟";
        if (changed && delta!=0) line+="，调整后还剩 "+proposal.remaining(now)+" 分钟。\n从原结束时间"+
                (delta>0 ? "延长 " : "缩短 ")+Math.abs(delta)+" 分钟";
        line+="。";
        if (!changed && (delta!=0 || mode!=task.mode())) line+="这个时间已不适用，请重新选择。";
        if (!task.clock()) {
            line+="\n"+(changed ? "调整后" : "目前")+"，"+HomeAgent.policy(mode)+"。";
            if (owner.doorCount()>1) line+="\n多项来访共用提醒。"+HomeAgent.policy(changed ? proposal.shared : owner.shared())+"。";
        }
        if (owner.needsReview()) line+="\n待核对的提醒会保留。";
        page.show(summary,line+"\n其他任务的结束时间不变。");
        accept.setEnabled(changed);
        accept.setAlpha(changed ? 1f : .55f);
    }
}
