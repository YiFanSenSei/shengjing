package org.shengjing.phone;

import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import java.util.EnumSet;
import org.shengjing.phone.TouchSignals.Signal;

/** Local setup and practice. No microphone, network, simulated alerts or watch confirmations. */
public final class AccessActivity extends PhoneScreen {
    private LinearLayout body;
    private int generation;
    private boolean family;
    private String profile;
    private EnumSet<Signal> chosen;
    private static final String[] PROFILES={"standard","elder","hearing","combined"};
    private static String name(String key){
        return switch(key){
            case "elder" -> "长辈模式";
            case "hearing" -> "听障模式";
            case "combined" -> "长辈模式＋醒目提醒";
            default -> "标准模式";
        };
    }

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        layout.addView(body);
        home("");
    }
    @Override protected void onPause(){
        // A hand-off ends on backgrounding, including task switching and screen locking.
        if(family)home("协助已退出，未保存更改。");
        super.onPause();
    }
    private void page(String title){
        generation++;
        body.removeAllViews();
        revealContent(body);
        if(android.os.Build.VERSION.SDK_INT>=28)body.setAccessibilityPaneTitle(title);
        heading(body,title,28);
        scroller.scrollTo(0,0);
        if(family)action(body,"退出协助，不保存",()->home("协助已退出，未保存更改。"));
    }
    private Button action(LinearLayout parent,String label,Runnable run){
        int source=generation;
        return button(parent,label,()->{
            if(source==generation && !isFinishing() && !isDestroyed())run.run();
        });
    }
    private void home(String message){
        family=false;
        profile=app.store.visual("elder")?(app.store.visual("hearing")?"combined":"elder"):
                app.store.visual("hearing")?"hearing":"standard";
        chosen=TouchSignals.selected(this);
        page("看得清，分得出");
        if(!message.isEmpty())text(body,message,19);
        LinearLayout start=card(body);
        heading(start,name(profile),22);
        text(start,chosen.isEmpty()?"沿用原有通知节奏":"已选分明节奏 · "+labels(chosen),18);
        primary(action(start,"节奏辨认练习",this::practice));
        action(start,"自定义提醒节奏",this::chooseRhythm);
        action(start,"请家人帮我设置",this::consent);
        LinearLayout display=card(body);
        mark(heading(display,"显示模式",22),R.drawable.ic_tune);
        text(display,"点选立即生效。可在显示设置中继续微调。",18);
        for(String key:PROFILES){
            Button choice=action(display,name(key),()->{
                app.store.profile(key);
                appearance();
                home("已切换至"+name(key));
            });
            choice.setSelected(profile.equals(key));
            if(profile.equals(key))primary(choice);
        }
        LinearLayout test=card(body);
        mark(heading(test,"检查真实提醒",22),R.drawable.ic_watch);
        text(test,"手机振动受系统设置控制。手表可能使用自己的节奏，请分别核对。",18);
        action(test,"打开权限与手表测试",()->go(SetupActivity.class));
        for(Signal s:chosen)action(test,"系统设置 · "+s.title+"分明节奏",()->channelSettings(s.channel()));
    }
    private static String labels(EnumSet<Signal> list){
        java.util.StringJoiner text=new java.util.StringJoiner("、");
        for(Signal s:list)text.add(s.title);
        return text.toString();
    }
    private void consent(){
        page("请家人帮我设置");
        LinearLayout panel=card(body);
        heading(panel,"先由本人同意",23);
        text(panel,"请让信任的家人在身边帮忙。只在这台手机上调整显示和节奏，可试振。请勿把已解锁的手机交给陌生人。",19);
        text(panel,"协助功能不会远程连接、发送资料或打开麦克风。若正在监听，原来的提醒会继续。返回或切到后台即放弃草稿。",18);
        primary(action(panel,"同意本次协助",()->{family=true;chooseDisplay();}));
        action(panel,"暂不协助",()->home(""));
    }
    private void chooseDisplay(){
        page("1 / 3  选显示模式");
        LinearLayout panel=card(body);
        text(panel,"请和本人一起选择。长辈模式简化首页、放大文字，也可同时选用醒目提醒。",19);
        RadioGroup group=new RadioGroup(this);
        panel.addView(group);
        int source=generation;
        for(String key:PROFILES)option(group,name(key),profile.equals(key))
                .setOnCheckedChangeListener((button,on)->{if(on && family && source==generation)profile=key;});
        primary(action(panel,"下一步，选提醒节奏",this::chooseRhythm));
    }
    private void chooseRhythm(){
        page(family?"2 / 3  选提醒节奏":"自定义提醒节奏");
        LinearLayout notes=card(body);
        text(notes,"每种声音可以单独选用分明节奏。打开后会使用对应的新通知类别，原类别的关闭或静音仍有效。",18);
        text(notes,"学习时的敲门和待确认铃声沿用原设置。试振只在本机短暂演示，和实际通知可能有差异。",17);
        action(notes,"全部使用分明节奏",()->{chosen=EnumSet.allOf(Signal.class);chooseRhythm();});
        action(notes,"恢复原节奏",()->{chosen.clear();chooseRhythm();});
        int source=generation;
        for(Signal signal:Signal.values()){
            LinearLayout card=card(body);
            boolean both=signal==Signal.BOTH;
            LinearLayout preview=new LinearLayout(this);
            preview.setOrientation(LinearLayout.VERTICAL);
            toggle(card,signal.title+" · 分明节奏",chosen.contains(signal),(v,on)->{
                if(source!=generation)return;
                if(on)chosen.add(signal);else chosen.remove(signal);
                sample(preview,signal);
            });
            if(both)text(card,"居家时，门口和闹钟在 15 秒内先后提醒，上一条还没处理时，第二条可使用组合节奏。关闭后各自提醒。",17);
            card.addView(preview);
            sample(preview,signal);
        }
        primary(action(body,family?"下一步，和本人核对":"保存提醒节奏",family?this::review:this::applyChoices));
        if(family)action(body,"上一步，选显示模式",this::chooseDisplay);
        else action(body,"放弃更改",()->home(""));
    }
    private void sample(LinearLayout preview,Signal signal){
        preview.removeAllViews();
        boolean expanded=chosen.contains(signal);
        if(signal==Signal.BOTH && !expanded){
            text(preview,"开启后使用"+description(signal,true),18);
            return;
        }
        if(signal!=Signal.BOTH)text(preview,(expanded?"原节奏为":"分明节奏为")+description(signal,!expanded),17);
        chart(preview,signal,expanded);
        previewButton(preview,signal,expanded,"试振 · "+signal.title+(expanded?"分明节奏":"原节奏"));
    }
    private void review(){
        page("3 / 3  请本人确认");
        LinearLayout panel=card(body);
        heading(panel,name(profile),22);
        text(panel,chosen.isEmpty()?"全部沿用原有通知节奏。":"以下提醒改用分明节奏，其他沿用原设置。\n"+labels(chosen),19);
        text(panel,"请本人核对下方节奏。试振不会产生通知。保存后可在权限与手表页面测试实际提醒。",17);
        for(Signal s:included()){
            LinearLayout sample=card(body);
            heading(sample,s.title,21);
            chart(sample,s,chosen.contains(s));
            previewButton(sample,s,chosen.contains(s),"试振 · "+s.title);
        }
        primary(action(body,"本人确认并保存",this::applyChoices));
        action(body,"上一步，选提醒节奏",this::chooseRhythm);
    }
    private void applyChoices(){
        if(!TouchSignals.save(this,chosen)){
            text(body,"系统未能设置通知类别。未切换节奏，请检查系统通知设置。",19);return;
        }
        if(family){
            app.store.profile(profile);
            appearance();
        }
        home(family?"已保存显示和节奏，本次协助已结束。":"已保存提醒节奏。");
    }
    private static String description(Signal s,boolean expanded){
        return SetupActivity.vibrationDescription(s.pattern(expanded));
    }
    private void chart(LinearLayout parent,Signal signal,boolean expanded){
        // Static bars stay readable with motion reduced. The text is also the screen reader label.
        LinearLayout bars=new LinearLayout(this);
        // Share a time scale so two short taps look different from two long pulses.
        bars.setWeightSum(2100f);
        bars.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        bars.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        bars.setPadding(0,dp(8),0,dp(8));
        long[] pattern=signal.pattern(expanded);
        for(int i=1;i<pattern.length;i++){
            View piece=new View(this);
            if(i%2==1){
                GradientDrawable bar=new GradientDrawable();
                bar.setCornerRadius(dp(7));
                bar.setColor(BLUE);
                piece.setBackground(bar);
            }
            bars.addView(piece,new LinearLayout.LayoutParams(0,dp(14),pattern[i]));
        }
        parent.addView(bars,new LinearLayout.LayoutParams(-1,-2));
        text(parent,description(signal,expanded),20);
    }
    private void previewButton(LinearLayout parent,Signal s,boolean expanded,String label){
        TextView note=text(parent,"",17);
        note.setVisibility(View.GONE);
        note.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        action(parent,label,()->{
            note.setVisibility(View.VISIBLE);
            show(note,TouchSignals.preview(app,s,expanded)?"已请求手机试振，请以实际感受为准。":"未试振，请检查通知、静音、勿扰或暂停状态。");
        });
    }
    private EnumSet<Signal> included(){
        EnumSet<Signal> pool=EnumSet.allOf(Signal.class);
        if(!chosen.contains(Signal.BOTH))pool.remove(Signal.BOTH);
        return pool;
    }
    private void practice(){
        page("节奏辨认练习");
        LinearLayout panel=card(body);
        heading(panel,"先认一认",22);
        text(panel,"按居家方案练习。看节奏时，短条是短振，长条是长振。练习不发送通知、不写提醒记录。",18);
        primary(action(panel,"开始看节奏",()->question(new RhythmDrill(included()),false)));
        action(panel,"只凭振动练习",()->question(new RhythmDrill(included()),true));
        for(Signal s:included()){
            LinearLayout sample=card(body);
            heading(sample,s.title,21);
            chart(sample,s,chosen.contains(s));
            previewButton(sample,s,chosen.contains(s),"试振 · "+s.title);
        }
        if(!chosen.contains(Signal.BOTH))text(body,"在自定义提醒节奏中打开「门口和闹钟」，可加练组合节奏。",18);
        action(body,"返回显示与提醒",()->home(""));
    }
    private void question(RhythmDrill drill,boolean touch){
        page("第 "+(drill.answered()+1)+" / "+drill.total()+" 题");
        LinearLayout panel=card(body);
        Signal expected=drill.current();
        heading(panel,"这是哪种提醒？",22);
        LinearLayout answers=new LinearLayout(this);
        answers.setOrientation(LinearLayout.VERTICAL);
        if(touch){
            TextView note=text(panel,"点一下试振。没感觉到时，可以退出改为看节奏。",18);
            note.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            answers.setVisibility(View.GONE);
            action(panel,"播放本题振动",()->{
                boolean requested=TouchSignals.preview(app,expected,chosen.contains(expected));
                show(note,requested?"已请求手机试振。":"未试振，请检查暂停、通知、静音或勿扰设置。");
                answers.setVisibility(requested?View.VISIBLE:View.GONE);
            });
        }else chart(panel,expected,chosen.contains(expected));
        panel.addView(answers);
        for(Signal s:included())action(answers,s.title,()->{
            if(answers.getVisibility()!=View.VISIBLE)return;
            boolean correct=drill.answer(s);
            page(correct?"答对了":"再认一认");
            LinearLayout result=card(body);
            heading(result,"这一题是"+expected.title,22);
            chart(result,expected,chosen.contains(expected));
            if(!correct){
                text(result,"你选了"+s.title+"，它的节奏是",18);
                chart(result,s,chosen.contains(s));
            }
            if(drill.finished())primary(action(result,"查看练习结果",()->summary(drill,touch)));
            else primary(action(result,"下一题",()->question(drill,touch)));
            action(body,"结束练习",()->home(""));
        });
        action(body,"退出练习",this::practice);
    }
    private void summary(RhythmDrill drill,boolean touch){
        page(touch?"振动辨认结果":"看节奏结果");
        LinearLayout panel=card(body);
        heading(panel,"答对 "+drill.correct()+" / "+drill.total()+" 题",23);
        if(!drill.missed().isEmpty()){
            text(panel,"可以再熟悉一下"+labels(drill.missed())+"。",19);
            primary(action(panel,"只练错题",()->question(new RhythmDrill(drill.missed()),touch)));
            EnumSet<Signal> alternatives=drill.missed();
            alternatives.remove(Signal.BOTH);
            if(!alternatives.isEmpty()){
                text(panel,"也可给"+labels(alternatives)+"换一种节奏，预览后再决定是否保存。",18);
                action(panel,"为错题试用另一种节奏",()->{
                    for(Signal s:alternatives)if(!chosen.add(s))chosen.remove(s);
                    chooseRhythm();
                });
            }
        } else text(panel,"本轮全部答对。可到手表测试中再确认实际效果。",18);
        text(panel,"成绩只在本轮显示，不能说明手机和手表的实际到达率。",17);
        action(panel,"再练一轮",this::practice);
        action(panel,"完成练习",()->home(""));
    }
}
