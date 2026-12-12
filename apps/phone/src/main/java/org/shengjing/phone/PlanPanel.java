package org.shengjing.phone;

import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import org.shengjing.core.HomeAgent;
import org.shengjing.core.PlanReview;

/** Single-use consent screen. All UI and checks are on the main thread. */
final class PlanPanel {
    private final HomeActivity page;
    private final LinearLayout form, panel;
    private final EditText server, code;
    private final TextView status;
    private final Button send;
    private final PlanReview review;
    private String sentence;
    private PlanWire pending;
    private final Runnable timeout=()->failed("等候超时。可以继续使用本机计划。");
    private boolean closed;
    private boolean attempted;

    PlanPanel(HomeActivity page, LinearLayout form, String sentence, PlanReview review) {
        this.page=page;
        this.form=form;
        this.review=review;
        this.sentence=sentence;
        form.setVisibility(View.GONE);
        panel=page.card((LinearLayout)form.getParent());
        panel.setBackground(new Glass.Surface(page,Glass.ACCENT,26));
        page.heading(panel,"这次会发出什么？",22);
        page.text(panel,sentence,19);
        page.text(panel,review.describe(),17);
        page.text(panel,"仅本次发送上面的原句、任务类别和声音线索。团队服务会把这些内容交给 DeepSeek 生成草稿。请先删去姓名、地址等隐私。",16);
        page.text(panel,"不会上传录音、提醒记录或习惯。结果要由你核对。可以随时返回本机，已经发出的内容无法撤回。",16);
        page.heading(panel,"连接你的团队服务",19);
        page.text(panel,"只填写可信团队提供的地址与配对码。请勿填写模型密钥。离开页面会清空。",16);
        server=editor("服务地址",InputType.TYPE_TEXT_VARIATION_URI);
        code=editor("配对码",InputType.TYPE_TEXT_VARIATION_PASSWORD);
        status=page.text(panel,"",17);
        status.setVisibility(View.GONE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        send=page.button(panel,"同意并发送这一次",this::start);
        page.primary(send);
        page.button(panel,"返回本机规划",()->page.leavePanel(this,"已返回本机。"));
        page.scroller.scrollTo(0,0);
    }

    private EditText editor(String hint,int variation) {
        EditText editor=new EditText(page);
        editor.setHint(hint);
        editor.setContentDescription(hint);
        editor.setSaveEnabled(false);
        editor.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        editor.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|variation);
        editor.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        editor.setSingleLine(true);
        editor.setTextSize(17);
        editor.setTextColor(PhoneScreen.INK);
        editor.setHintTextColor(PhoneScreen.MUTED);
        editor.setMinHeight(page.dp(54));
        panel.addView(editor,new LinearLayout.LayoutParams(-1,-2));
        return editor;
    }

    private void report(String message) {
        page.show(status,message);
        status.setVisibility(View.VISIBLE);
    }

    boolean valid() { return !closed && page.currentReview(review); }

    private void start() {
        if (closed || attempted) return;
        if (!valid()) { page.leavePanel(this,"情况已变化，请重新核对。"); return; }
        String endpoint=server.getText().toString().trim();
        String pairing=code.getText().toString().trim();
        if (!PlanWire.validEndpoint(endpoint) || !PlanWire.validToken(pairing)) {
            report("检查 HTTPS 地址和 16 到 64 位团队配对码。地址不要附加路径。");
            return;
        }
        attempted=true;
        send.setEnabled(false);
        send.setAlpha(.5f);
        page.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(code.getWindowToken(),0);
        server.setEnabled(false);
        code.setText("");
        code.setVisibility(View.GONE);
        report("正在整理这次计划。本机提醒照常工作。");
        PlanWire call=page.wireFactory.get();
        pending=call;
        page.handler.postDelayed(timeout,14000);
        // Capture only immutable request values for the worker. The microphone and event
        // engine are neither consulted on this thread nor blocked waiting for the result.
        String request=sentence;
        page.plannerExecutor.execute(()->{
            PlanWire.Reply output=null;
            try { output=call.request(endpoint,pairing,request,review.active,review.scene); }
            catch (IOException | RuntimeException ignored) { /* no secret-bearing messages */ }
            PlanWire.Reply result=output;
            page.handler.post(()->complete(call,result));
        });
    }

    private void failed(String reason) {
        if (closed || pending==null) return;
        pending.cancel();
        pending=null;
        report(reason);
    }

    private void complete(PlanWire call,PlanWire.Reply result) {
        if (closed || pending!=call) return;
        pending=null;
        page.handler.removeCallbacks(timeout);
        if (!valid()) { page.leavePanel(this,"任务或线索已变，未采用旧建议。"); return; }
        if (result==null) {
            report("未取得可用的计划。请检查配对、网络或今日额度。可以返回本机继续。");
            return;
        }
        if (!"PLAN".equals(result.status)) {
            report("CLARIFY".equals(result.status) ? "还需要说清楚要等的事和时长。请返回本机分开写。" :
                    "只能留意来访或已有铃声。没有开始任务。");
            return;
        }
        HomeAgent.Plan plan=page.checkReply(review,sentence,result.items);
        if (plan==null) {
            report("计划与原句或当前任务不一致，已拦下。请返回本机逐项选择。");
            return;
        }
        if (!"deepseek".equals(result.source)) {
            StringBuilder preview=new StringBuilder("模拟服务返回了示例，不能启动真实任务。");
            for (HomeAgent.Choice c:plan.add)
                preview.append("\n").append(HomeAgent.title(c.goal)).append(" · ").append(c.minutes).append(" 分钟");
            report(preview.toString());
            return;
        }
        page.acceptReview(this,review,plan);
    }

    void close() {
        closed=true;
        sentence="";
        page.handler.removeCallbacks(timeout);
        if (pending!=null) pending.cancel();
        pending=null;
        code.setText("");
        server.setText("");
        panel.removeAllViews();
        if (panel.getParent() instanceof LinearLayout parent) parent.removeView(panel);
        form.setVisibility(View.VISIBLE);
    }
}
