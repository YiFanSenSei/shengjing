package org.shengjing.phone;

import android.text.InputType;
import android.os.SystemClock;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import org.shengjing.core.HomeAgent;
import org.shengjing.core.HomeRequest;
import org.shengjing.core.PlanReview;
import org.shengjing.core.SceneFollowUp;

/** Single-use consent screen. All UI and checks are on the main thread. */
final class PlanPanel {
    private final HomeActivity page;
    private final LinearLayout form, panel;
    private final EditText server, code;
    private final TextView status;
    private final Button send, probe, localFollowUp;
    private final PlanReview review;
    private final PhonePair pair;
    private final AppFiling service;
    private String sentence;
    private volatile PlanWire pending;
    private final Runnable timeout=()->failed("等候超时。可以继续使用本机计划。");
    private boolean closed;
    private boolean attempted, allowLocal;
    private String verifiedOrigin="", verifiedCode="";
    private PlanProvider provider;
    private long validUntil;

    PlanPanel(HomeActivity page, LinearLayout form, String sentence, PlanReview review, PhonePair pair,
              AppFiling service) {
        this.service=service;
        this.pair=service.direct() ? null : pair;
        this.page=page;
        this.form=form;
        this.review=review;
        this.sentence=sentence;
        form.setVisibility(View.GONE);
        LinearLayout container=(LinearLayout)form.getParent();
        panel=page.card(container);
        if (service.direct()) {
            // Keep progress and local recovery above the optional habit cards at large font sizes.
            container.removeView(panel);
            container.addView(panel,container.indexOfChild(form));
        }
        AssistantUi.labelled(page,page.heading(panel,service.direct() ?
                "这次的家庭计划" : "这次会发出什么？",22),R.drawable.ic_helper_spark);
        if (!service.direct()) {
            AssistantUi.quote(page,panel,sentence);
            page.text(panel,review.describe(),17);
        }
        if (service.direct()) {
            server=null;
            code=null;
            probe=null;
            provider=PlanProvider.DEEPSEEK;
        } else if (pair!=null) {
            server=null;
            code=null;
            probe=null;
            provider=pair.provider;
            page.heading(panel,switch (provider) {
                case MOCK -> "电脑演练 · 不调用模型";
                case CAMPUS -> "电脑转交校内模型服务";
                case DEEPSEEK -> "电脑转交 DeepSeek · 按量计费";
            },20);
            page.text(panel,pair.origin.startsWith("https://127.0.0.1:") ?
                    "连接方式为 USB，请保持数据线连接。" : "请与配对电脑保持在同一个可信网络。",16);
            page.text(panel,provider==PlanProvider.MOCK ? "仅发给配对电脑。电脑使用固定示例回答，不能启动真实任务。" :
                    "只将上面的内容经配对电脑交给"+provider.label+"。它会生成草稿，执行前还要由你确认。",17);
        } else {
            page.heading(panel,"连接你的团队服务",19);
            page.text(panel,"只填写可信团队的 HTTPS 地址和邀请码。请勿填写模型密钥。离开页面会清空。",16);
            server=editor("服务地址",InputType.TYPE_TEXT_VARIATION_URI);
            // Let the whole destination wrap at large font sizes before an invitation is sent.
            server.setHorizontallyScrolling(false);
            server.setMaxLines(Integer.MAX_VALUE);
            code=editor("邀请码",InputType.TYPE_TEXT_VARIATION_PASSWORD);
            page.text(panel,"检查只向该地址发送邀请码，不发送上面的内容，不调用模型。",16);
            probe=page.button(panel,"检查邀请码",this::checkAccess);
            page.primary(probe);
        }
        if (!service.direct()) page.text(panel,"请先删去姓名、地址等隐私。不会上传录音、提醒记录或习惯。已经发出的内容无法撤回。",16);
        status=page.text(panel,"",17);
        status.setVisibility(View.GONE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        send=service.direct() ? null : page.button(panel,"同意并发送这一次",this::sendOnce);
        if (send!=null) page.primary(send);
        if (send!=null && pair==null) {
            send.setVisibility(View.GONE);
            send.setEnabled(false);
        }
        localFollowUp=page.button(panel,"改用本机核对",()->{
            if (allowLocal && pending==null) page.tryLocal(this);
        });
        localFollowUp.setVisibility(View.GONE);
        AssistantUi.quiet(page,page.button(panel,"返回本机规划",()->page.leavePanel(this,"已返回本机。")));
        if (service.direct()) {
            AssistantUi.quote(page,panel,sentence);
            page.text(panel,review.describe(),17);
        }
        page.scroller.scrollTo(0,0);
        AssistantUi.reveal(page,panel);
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
        page.fieldStyle(editor);
        page.type(editor,17,54);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.setMargins(0,page.dp(5),0,page.dp(5));
        panel.addView(editor,params);
        return editor;
    }

    private void report(String message) {
        page.show(status,message);
        status.setVisibility(View.VISIBLE);
        status.setBackground(new Glass.Surface(page,Glass.ACCENT,16));
        status.setPadding(page.dp(14),page.dp(12),page.dp(14),page.dp(12));
        status.setTextColor(page.INK);
        AssistantUi.reveal(page,status);
    }

    boolean valid() { return !closed && page.currentReview(review) && (pair==null || pair.current(page)); }

    private void editing(boolean active) {
        server.setEnabled(active);
        code.setEnabled(active);
        probe.setEnabled(active);
        probe.setAlpha(active ? 1f : .5f);
    }

    private void checkAccess() {
        if (closed || pair!=null || attempted || pending!=null || !verifiedCode.isEmpty()) return;
        if (!valid()) { page.leavePanel(this,"情况已变化，请重新核对。"); return; }
        String origin=server.getText().toString().trim();
        String invite=code.getText().toString().trim();
        if (!PlanWire.validEndpoint(origin) || PlanWire.invitationMode(invite)==null) {
            report("请填写以 https:// 开头、不带路径的地址，使用团队发放的个人邀请码。旧配对码无法使用。");
            return;
        }
        page.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(panel.getWindowToken(),0);
        allowLocal=false;
        localFollowUp.setVisibility(View.GONE);
        editing(false);
        report("正在检查邀请码。还没有发送任务。");
        PlanWire call=page.wireFactory.get();
        pending=call;
        long started=SystemClock.elapsedRealtime();
        page.handler.postDelayed(timeout,8000);
        page.plannerExecutor.execute(()->{
            PlanWire.Access output=null;
            try {
                if (pending==call) output=call.access(origin,invite);
            } catch (IOException | RuntimeException ignored) { /* fixed messages only */ }
            PlanWire.Access result=output;
            page.handler.post(()->checked(call,origin,invite,started,result));
        });
    }

    static String problem(PlanWire.Failure reason,boolean paired,String fallback) {
        return switch (reason) {
            case CODE -> paired ? "电脑未接受本次配对，请检查电脑服务。" : "邀请码不正确或所选服务不匹配。";
            case EXPIRED -> paired ? "电脑配对已到期，请重新配对。" : "邀请码已过期或已撤销，请向团队申请新码。";
            case VERSION -> paired ? "电脑服务版本不匹配，请核对版本。" : "请检查地址，并确认服务已支持团队邀请。";
            case LIMIT -> "请求过于频繁或今日次数已用完，请稍后再试。";
            case BUSY -> "服务暂时繁忙。";
            case TIMEOUT -> "连接超时。";
            case MODE -> paired ? "服务与电脑配对来源不一致，已停止。" : "服务模式与邀请码不一致，已停止。";
            default -> fallback;
        };
    }

    private void checked(PlanWire call,String origin,String invite,long started,PlanWire.Access result) {
        if (closed || pending!=call) return;
        pending=null;
        page.handler.removeCallbacks(timeout);
        if (!valid()) { page.leavePanel(this,"情况已变化，请重新核对。"); return; }
        editing(true);
        if (result==null) {
            report(problem(call.failure(),false,"无法核实服务，请检查网络和地址。")+"未发送任务。");
            if (call.failure()==PlanWire.Failure.LIMIT) offerLocal(PlanProvider.invited(invite));
            return;
        }
        PlanProvider invited=PlanProvider.invited(invite);
        if (invited==null || !invited.source.equals(result.source) ||
                !origin.equals(server.getText().toString().trim()) ||
                !invite.equals(code.getText().toString().trim())) {
            report("连接信息已变化，请重新检查。未发送任务。");
            return;
        }
        validUntil=started+result.expiresIn*1000L;
        if (SystemClock.elapsedRealtime()>=validUntil || result.remaining<1) {
            report(result.remaining<1 ? "今日可用次数为 0。请返回本机规划。" :
                    "邀请码已到期，请向团队申请新码。");
            if (result.remaining<1) offerLocal(invited);
            return;
        }
        verifiedOrigin=origin;
        verifiedCode=invite;
        provider=invited;
        editing(false);
        code.setText("");
        code.setVisibility(View.GONE);
        probe.setText("已检查邀请码");
        String note=switch (provider) {
            case MOCK -> "模拟演练 · 只返回固定示例，不能启动任务。";
            case CAMPUS -> "团队服务会把上面的内容转交校内模型服务。只生成草稿，确认前不会执行。";
            case DEEPSEEK -> "真实规划 · 团队服务会把上面的内容转交 DeepSeek，按量计费。只生成草稿。";
        };
        report(note+"\n检查时今日可用 "+result.remaining+" 次。任务尚未发送。");
        send.setEnabled(true);
        send.setVisibility(View.VISIBLE);
    }

    void sendOnce() {
        if (closed || attempted || pending!=null || provider==null ||
                (!service.direct() && pair==null && verifiedCode.isEmpty())) return;
        if (!valid()) { page.leavePanel(this,"情况已变化，请重新核对。"); return; }
        String endpoint=pair!=null ? pair.origin : verifiedOrigin;
        String pairing=pair!=null ? pair.token : verifiedCode;
        if (!service.direct() && pair==null && (SystemClock.elapsedRealtime()>=validUntil ||
                !endpoint.equals(server.getText().toString().trim()))) {
            page.leavePanel(this,"邀请已到期或地址已变化，未发送。请重新检查。");
            return;
        }
        verifiedCode="";
        attempted=true;
        if (send!=null) {
            send.setEnabled(false);
            send.setAlpha(.5f);
        }
        page.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(panel.getWindowToken(),0);
        report("正在整理这次计划。本机提醒照常工作。");
        PlanWire call=pair==null ? page.wireFactory.get() : new PlanWire(pair);
        pending=call;
        page.handler.postDelayed(timeout,service.direct() ? 17000 : 14000);
        // Capture only immutable request values for the worker. The microphone and event
        // engine are neither consulted on this thread nor blocked waiting for the result.
        String request=sentence;
        page.plannerExecutor.execute(()->{
            PlanWire.Reply output=null;
            try {
                if (pending==call && service.direct())
                    output=call.direct(service,request,review.active,review.scene);
                else if (pending==call && (pair==null ? SystemClock.elapsedRealtime()<validUntil : pair.current(page)))
                    output=call.request(endpoint,pairing,request,review.active,review.scene);
            }
            catch (IOException | RuntimeException ignored) { /* no secret-bearing messages */ }
            PlanWire.Reply result=output;
            page.handler.post(()->complete(call,result));
        });
    }

    // Reparse the user's words locally only after a separate tap. Never reuse any returned item.
    private void offerLocal(PlanProvider source) {
        if (closed || pending!=null || source==null || source==PlanProvider.MOCK || !valid()) return;
        if (service.direct()) {
            allowLocal=true;
            localFollowUp.setText("改用本机规划");
            page.primary(localFollowUp);
            localFollowUp.setVisibility(View.VISIBLE);
            return;
        }
        boolean scene=SceneFollowUp.matches(sentence) &&
                ("DOOR".equals(review.scene) || "CLOCK".equals(review.scene) || "BOTH".equals(review.scene));
        boolean clarifyTime=HomeRequest.timeQuestion(sentence,review.active)!=null;
        if (!scene && !clarifyTime && !HomeRequest.parse(sentence).missing(review.active).understood) return;
        allowLocal=true;
        if (!scene) localFollowUp.setText(clarifyTime ? "在本机选择时长" : "用本机生成草稿");
        localFollowUp.setVisibility(View.VISIBLE);
    }

    private void failed(String reason) {
        if (closed || pending==null) return;
        pending.cancel();
        pending=null;
        if (!attempted) editing(true);
        report(attempted ? reason : "检查超时。未发送任务，可返回本机规划。");
        if (attempted) offerLocal(provider);
    }

    private static String directProblem(PlanWire.Failure failure) {
        return switch (failure) {
            case LIMIT -> "今天可用次数已用完或请求过于频繁。";
            case BUSY -> "云端暂时繁忙。";
            case TIMEOUT -> "等候超时。";
            case CODE, EXPIRED, MODE, VERSION -> "暂时无法验证云端服务。";
            default -> "未取得可用计划，请检查网络。";
        };
    }

    private void complete(PlanWire call,PlanWire.Reply result) {
        if (closed || pending!=call) return;
        pending=null;
        page.handler.removeCallbacks(timeout);
        if (!valid()) { page.leavePanel(this,"任务或线索已变，未采用旧建议。"); return; }
        if (result==null) {
            String message=service.direct() ? directProblem(call.failure()) :
                    problem(call.failure(),pair!=null,pair==null ? "未取得可用的计划。请检查网络或服务。" :
                    "未取得结果。请检查电脑服务窗口和连接。");
            report(message+"本机提醒仍可使用。");
            offerLocal(provider);
            return;
        }
        if (provider==null || !provider.source.equals(result.source)) {
            report("服务模式已变化，未采用建议。请返回本机规划。");
            if (service.direct()) offerLocal(provider);
            return;
        }
        if (provider==PlanProvider.MOCK && !"PLAN".equals(result.status)) {
            report(pair==null ? "已连接模拟服务，仅支持固定示例。请返回本机规划。" :
                    "已连到电脑演练服务。这句话没有对应计划，请用固定示例试连。");
            return;
        }
        if (!"PLAN".equals(result.status)) {
            report("CLARIFY".equals(result.status) ? "还需要核对等候对象或时长。没有开始任务。" :
                    "只能留意来访或已有铃声。没有开始任务。");
            if (service.direct() || "CLARIFY".equals(result.status)) offerLocal(provider);
            return;
        }
        HomeAgent.Plan plan=page.checkReply(review,sentence,result.items);
        if (plan==null) {
            report("计划与原句或当前任务不一致，已拦下。请返回本机逐项选择。");
            offerLocal(provider);
            return;
        }
        if (provider==PlanProvider.MOCK) {
            StringBuilder preview=new StringBuilder("已连接。模拟服务返回了示例，不能启动真实任务。");
            for (HomeAgent.Choice c:plan.add)
                preview.append("\n").append(HomeAgent.title(c.goal)).append(" · ").append(c.minutes).append(" 分钟");
            report(preview.toString());
            return;
        }
        page.acceptReview(this,review,plan,provider);
    }

    void close() {
        closed=true;
        sentence="";
        verifiedCode=verifiedOrigin="";
        provider=null;
        page.handler.removeCallbacks(timeout);
        if (pending!=null) pending.cancel();
        pending=null;
        if (code!=null) code.setText("");
        if (server!=null) server.setText("");
        panel.removeAllViews();
        if (panel.getParent() instanceof LinearLayout parent) parent.removeView(panel);
        form.setVisibility(View.VISIBLE);
    }
}
