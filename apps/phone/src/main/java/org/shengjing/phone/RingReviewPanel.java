package org.shengjing.phone;

import android.app.AlertDialog;
import android.widget.LinearLayout;
import java.util.function.Consumer;
import org.shengjing.core.EventHistory.Entry;
import org.shengjing.core.EventHistory.RingReview;

final class RingReviewPanel {
    private RingReviewPanel() {}

    static void show(PhoneScreen page, LinearLayout box, Entry e, boolean demo, Consumer<RingReview> save) {
        AssistantUi.labelled(page,page.heading(box,"刚才是什么铃声？",22),R.drawable.ic_bell);
        page.text(box,"保留最初的判断。核对后标为已看到，家庭任务还需单独确认。",17);
        for (RingReview choice:RingReview.values()) {
            if (choice==RingReview.NONE || choice==e.review) continue;
            String label=(choice==RingReview.DOORBELL || choice==RingReview.ALARM ? "是" : "")+choice.title;
            android.widget.Button action=page.button(box,label,()->new AlertDialog.Builder(page)
                    .setTitle("核对为「"+choice.title+"」？")
                    .setMessage((choice==RingReview.UNSURE ?
                            (demo ? "这条模拟铃声暂不分配给任务。" : "暂不分配给任务。可稍后在提醒记录中补充类别。") :
                            "仅核对这一条铃声，保存后无法改选。")+"不会自动训练模型或结束任务。")
                    .setNegativeButton("返回",null)
                    .setPositiveButton("保存核对",(d,w)->{
                        if (!page.isFinishing() && !page.isDestroyed()) save.accept(choice);
                    }).show());
            if (choice==RingReview.DOORBELL || choice==RingReview.ALARM)
                AssistantUi.row(page,action,choice==RingReview.DOORBELL?R.drawable.ic_bell:R.drawable.ic_helper_clock,true);
        }
    }
}
