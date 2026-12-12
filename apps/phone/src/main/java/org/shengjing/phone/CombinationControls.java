package org.shengjing.phone;

import android.app.AlertDialog;
import android.widget.LinearLayout;
import org.shengjing.core.HouseholdHabits;

/** Consent and reversible local learning are separate from per-goal preferences. */
final class CombinationControls {
    private final HomeActivity page;
    private AlertDialog pending;

    CombinationControls(HomeActivity page) { this.page=page; }
    void close() {
        if (pending!=null) pending.dismiss();
        pending=null;
    }

    private void confirm(String title,String detail,String button,Runnable action) {
        if (!page.canEditHabits()) return;
        close();
        long revision=page.app.habits.revision();
        pending=new AlertDialog.Builder(page).setTitle(title).setMessage(detail)
                .setNegativeButton("取消",null)
                .setPositiveButton(button,(dialog,which)->{
                    if (dialog!=pending || !page.canEditHabits() || page.app.habits.revision()!=revision) return;
                    pending=null;
                    action.run();
                    save();
                }).show();
    }
    private void save() {
        page.app.store.saveHabits(page.app.habits);
        page.app.quietHabitsUntil=0;
        page.habitsChanged();
    }
    void render(LinearLayout parent,long now) {
        HouseholdHabits memory=page.app.habits;
        LinearLayout box=page.card(parent);
        page.heading(box,"常用组合学习"+(memory.enabled() ? " · 已开启" : " · 已关闭"),20);
        if (!memory.enabled()) {
            page.text(box,"经你同意后，记住常一起安排的任务和时长。以后可建议补上漏选的一项。",17);
            page.button(box,"了解并开启组合学习",()->confirm("记住常用组合？",
                    "仅在本机保留最近 12 次你主动安排并启动的居家组合和时长。至少 3 次相同才会建议。"+
                    "不保存原句、声音或时间点。演练、云端和推荐的计划不计入。可随时撤回或清空。",
                    "同意并开启",()->memory.setEnabled(true)));
            return;
        }
        page.text(box,memory.explain(),17);
        page.text(box,"只在居家模式记录主动开始的多项安排。不会自动启动任务或另发通知。",16);
        if (now<page.app.quietHabitsUntil)
            page.button(box,"恢复组合建议",()->{ if (page.canEditHabits()) save(); });
        if (memory.hasMemory()) {
            page.button(box,"撤回上一次组合",()->{
                if (page.canEditHabits() && memory.undo()) save();
            });
            page.button(box,"清空组合记录",()->confirm("清空组合记录？",
                    "保留学习开关和单项习惯，正在进行的任务照常继续。","清空",memory::clear));
        }
        page.button(box,"关闭并清空组合学习",()->confirm("关闭并清空组合学习？",
                "删除所有组合记录。已记住的单项习惯和正在进行的任务不变。","关闭并清空",()->memory.setEnabled(false)));
    }
}
