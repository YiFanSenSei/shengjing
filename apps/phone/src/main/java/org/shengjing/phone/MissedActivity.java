package org.shengjing.phone;

import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import org.shengjing.core.ListeningConditions;
import org.shengjing.core.MissedCues;
import org.shengjing.core.Policy.Kind;

/** Explain a recent decision on request without opening the microphone or saving a query. */
public final class MissedActivity extends PhoneScreen {
    private Kind kind=Kind.KNOCK;
    private TextView verdict,reason,context;
    private Button next;
    private Class<? extends PhoneScreen> target;
    private record Tip(String title,String detail,String action,Class<? extends PhoneScreen> page){}

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        heading(layout,"刚才没提醒？",28);
        text(layout,"选一种声音，看看过去 30 秒内的处理线索。",17);
        LinearLayout box=card();
        RadioGroup group=new RadioGroup(this);
        box.addView(group);
        for(Kind choice:Kind.values()){
            option(group,choice.title,kind==choice).setOnCheckedChangeListener((v,on)->{
                if(on){kind=choice;refresh();}
            });
        }
        LinearLayout result=card();
        result.setBackground(new Glass.Surface(this,Glass.ACCENT,26));
        verdict=heading(result,"",23);
        verdict.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        reason=text(result,"",19);
        context=text(result,"",16);
        next=button(result,"",()->go(target));
        primary(next);
        navigation(result,"核对提醒记录",R.drawable.ic_history,HistoryActivity.class);
        text(layout,"这是一段时间内的线索，不能确定就是你听到的那一次。仅在本机临时分析，停止监听、清空记录或更改提醒策略会清除线索。",16);
        button(layout,"返回",this::finish);
    }

    private Tip setup(String title,String detail){
        return new Tip(title,detail,"检查权限和手表",SetupActivity.class);
    }
    private Tip tune(String title,String detail){
        return new Tip(title,detail,"查看提醒设置",OptionsActivity.class);
    }
    private Tip learn(String title,String detail){
        return new Tip(title,detail,"核对或学习家里的声音",SoundLearningActivity.class);
    }
    private Tip advice(MissedCues.Finding finding){
        if(!app.listening)return new Tip("现在没有监听","在首页开始监听，重现一次声音后再来查看。","回到首页",MainActivity.class);
        if(app.policy.isQuiet())return tune("真实提醒已暂停","仍在收音。恢复提醒后再试一次。");
        if(!app.policy.isEnabled(kind))return tune("未关注"+kind.title,"在关注的声音里开启这一项，再试一次。");
        if(!microphone())return setup("麦克风权限未开启","允许使用麦克风，再回到首页检查监听状态。");
        if(!Alerts.available(this,Alerts.channel(kind,app.policy.getScene())))
            return setup("当前通知不可用","检查手机通知总开关和"+kind.title+"的通知类别。");
        return switch(finding.cause()){
            case EMPTY -> setup("还没有近期线索","确认监听已启动，等待几秒再试。");
            case INTERRUPTED -> setup("声音处理没有跟上","检查麦克风占用和监听状态，再重试。");
            case NO_INPUT -> setup("连续没有输入信号","检查麦克风是否被遮挡或被系统关闭。");
            case BLOCKED -> setup("当时通知被拦截","检查对应通知类别，也请检查待确认铃声的设置。");
            case FAILED -> setup("未能发出通知","请先测试一次手机通知，再查看手表同步。");
            case REQUESTED -> setup("已请求手机通知","无法确认手机是否振动、手表是否收到。请测试振动和手表同步。");
            case AMBIGUOUS -> learn("当时发出了待确认铃声请求","门铃和闹钟有相似线索。分别核对两种声音，检查是否需要重新学习。");
            case OTHER_RING -> learn("近期还有另一类铃声记录","先核对时间和类型。如确实认错，可在记录里反馈，再用自家铃声核对。");
            case INTERVAL -> tune("有一次落在提醒间隔内","近期已有同类提醒。查看当前场景的间隔，间隔结束后再试。");
            case GROUPED -> tune("有线索被合并","连续的声音可能只提醒一次。核对上一次记录，等声音停下后再试。");
            case WEAK -> learn("有相似线索，还不足以确认","把手机靠近声源再试。如果总是漏掉同一种声音，可以在家里重新学习。");
            case INCONCLUSIVE -> learn("暂时无法判断原因","检查摆放位置，让同一个声音再响一次。仅凭这些线索不能认定发生了漏报。");
        };
    }

    @Override void refresh(){
        long now=SystemClock.elapsedRealtime();
        MissedCues.Finding finding=app.clues.inspect(now,kind);
        Tip tip=advice(finding);
        show(verdict,tip.title);
        show(reason,tip.detail);
        String note="";
        if(app.listening && !app.policy.isQuiet() && app.policy.isEnabled(kind)){
            MissedCues.Finding previous=app.clues.lastDelivery(now,kind);
            if(finding.cause()==MissedCues.Cause.WEAK && previous.ageSeconds()>finding.ageSeconds()){
                String earlier=switch(previous.cause()){
                    case REQUESTED -> "曾请求通知";
                    case FAILED -> "曾尝试通知但失败";
                    case BLOCKED -> "有通知被拦截";
                    case AMBIGUOUS -> "有一条铃声待确认";
                    default -> "有一次提醒记录";
                };
                note=previous.ageSeconds()+" 秒前"+earlier+"。\n"+finding.ageSeconds()+" 秒前又出现较弱的相似线索，无法确定是否有第二次声音。\n";
            }
            if(finding.delayed())note+="近期有处理延迟。";
            if(app.conditions.current(now)==ListeningConditions.Hint.HIGH_INPUT)note+="附近持续较响，可以换个位置再试。";
        }
        show(context,note);
        context.setVisibility(note.isEmpty()?View.GONE:View.VISIBLE);
        if(!next.isPressed()){target=tip.page;show(next,tip.action);}
    }
}
