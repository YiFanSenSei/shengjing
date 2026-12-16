package org.shengjing.phone;

import android.content.*;
import android.os.*;
import android.widget.*;
import org.shengjing.core.Policy;
public final class OptionsActivity extends PhoneScreen {
    private TextView sceneRules;
    private Switch quiet;
    @Override void refresh(){quiet.setChecked(app.policy.isQuiet());}
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        heading(layout,"场景与提醒设置",28);
        LinearLayout sounds=card();
        TextView soundTitle=heading(sounds,"关注的声音",22);
        soundTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_bell,0,0,0);
        soundTitle.setCompoundDrawablePadding(dp(10));
        for(Policy.Kind kind:Policy.Kind.values()){
            toggle(sounds,kind.title,app.policy.isEnabled(kind),(view,on)->{
                app.policy.setEnabled(kind,on);
                app.saveSettings();
            });
        }
        quiet=toggle(sounds,"暂停声音提醒",app.policy.isQuiet(),(view,on)->app.setQuiet(on));
        text(sounds,"暂停提醒仍在收音，任务按原时间到期，恢复后不会补发。调整声音设置会断开辅助连接。要关闭麦克风和结束任务，请回到首页停止监听。",17);

        LinearLayout display=card();
        heading(display,"显示与动效",22);
        navigation(display,"显示模式与振动练习",R.drawable.ic_watch,AccessActivity.class);
        contrastControl(display);
        followSystem(display);
        text(display,"长辈模式始终使用大字、纯色和减少动效，切回标准模式可恢复下方偏好。",16);
        toggle(display,"加大正文和按钮",app.store.visual("readable"),(view,on)->{
            app.store.visual("readable",on);appearance();
        });
        text(display,"正文至少 20 sp，按钮更大，仍跟随系统字号。",16);
        toggle(display,"减少透明效果",app.store.visual("opaque"),(view,on)->{
            app.store.visual("opaque",on);appearance();
        });
        toggle(display,"减少动态效果",app.store.visual("reduce_motion"),(view,on)->{
            app.store.visual("reduce_motion",on);appearance();
        });
        text(display,"用纯色衬底看清文字，或让首页声波保持静止。这些设置不会改变声音识别和手表振动。",16);

        LinearLayout settings=card();
        heading(settings,"日常场景",22);
        RadioGroup scenes=new RadioGroup(this);
        settings.addView(scenes);
        for(Policy.Scene scene:Policy.Scene.values()) {
            RadioButton choice=option(scenes,scene.title,app.policy.getScene()==scene);
            choice.setOnCheckedChangeListener((view,checked)-> {
                if(checked) {
                    app.policy.setScene(scene);
                    app.saveSettings();
                    updateSceneRules();
                }
            });
        }
        sceneRules=text(settings,"",18);
        updateSceneRules();
        toggle(settings,"学习时缩短敲门间隔",app.policy.isExpectingVisitors(),(view,on)->{
            app.policy.setExpectingVisitors(on);
            app.saveSettings();
            updateSceneRules();
        });
        text(settings,"开启后，学习场景的敲门间隔从 60 秒缩短到 30 秒。已采纳的少提醒偏好优先生效。",17);
        button(settings,"比较两次来访会怎样提醒",this::previewKnocks);
        button(layout,"返回首页",this::finish);
    }
    private void updateSceneRules() {
        if(sceneRules==null) return;
        StringBuilder rules = new StringBuilder("常规提醒间隔");
        for (Policy.Kind kind : Policy.Kind.values()) {
            rules.append("\n").append(kind.title).append("  ").append(app.policy.cooldown(kind)/1000).append(" 秒");
            if (app.policy.isLessFrequent(app.policy.getScene(), kind)) rules.append("（个人偏好）");
        }
        sceneRules.setText(rules.toString());
    }
    private void previewKnocks() {
        LinearLayout body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16),0,dp(16),0);
        text(body,"演练只比较常规提醒间隔，按每次敲门均被识别来计算。等候任务中的补提醒另计。",16);
        Spinner repeat=spacing(body,"同一个人又敲一次",new int[]{1,8,20},1);
        Spinner arrival=spacing(body,"另一位来客敲门",new int[]{25,40,70,125},1);
        TextView results=text(body,"",18);
        Runnable update=()->{
            int repeatSeconds=(Integer)repeat.getSelectedItem();
            int arrivalSeconds=(Integer)arrival.getSelectedItem();
            results.setText(compareSpacing(repeatSeconds,arrivalSeconds));
        };
        AdapterView.OnItemSelectedListener listener=new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> parent,android.view.View view,int position,long id){update.run();}
            public void onNothingSelected(AdapterView<?> parent){}
        };
        repeat.setOnItemSelectedListener(listener);
        arrival.setOnItemSelectedListener(listener);
        update.run();
        ScrollView scroll=new ScrollView(this);
        scroll.addView(body);
        new android.app.AlertDialog.Builder(this).setTitle("来访提醒对照演练")
            .setView(scroll).setPositiveButton("关闭",null).show();
    }

    private Spinner spacing(LinearLayout parent,String title,int[] seconds,int initial){
        TextView label=text(parent,title+"（秒）",18);
        Spinner choices=new Spinner(this);
        choices.setId(android.view.View.generateViewId());
        label.setLabelFor(choices.getId());
        choices.setMinimumHeight(dp(48));
        ArrayAdapter<Integer> items=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item);
        for(int value:seconds)items.add(value);
        items.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        choices.setAdapter(items);choices.setSelection(initial);parent.addView(choices);
        return choices;
    }

    String compareSpacing(int repeat,int arrival){
        return "各场景按当前关注、暂停和个人偏好演练。\n"
            +scenario("居家",Policy.Scene.HOME,false,repeat,arrival)+"\n"
            +scenario("学习",Policy.Scene.STUDY,false,repeat,arrival)+"\n"
            +scenario("学习等人",Policy.Scene.STUDY,true,repeat,arrival);
    }

    private String scenario(String title,Policy.Scene scene,boolean visitors,int repeat,int arrival){
        Policy preview=new Policy();
        Policy.Kind kind=Policy.Kind.KNOCK;
        preview.setScene(scene);preview.setExpectingVisitors(visitors);
        preview.setLessFrequent(scene,kind,app.policy.isLessFrequent(scene,kind));
        preview.setEnabled(kind,app.policy.isEnabled(kind));preview.setQuiet(app.policy.isQuiet());
        preview.setEnhanced(app.policy.isEnhanced());
        return title+"（"+preview.cooldown(kind)/1000+" 秒）\n首次："+outcome(preview,0)
            +"；同人再敲："+outcome(preview,repeat)+"；新来客："+outcome(preview,arrival)+"。";
    }

    private static String outcome(Policy preview,int seconds){
        Policy.Decision decision=preview.observe(Policy.Kind.KNOCK,.80f,seconds*1000L);
        return decision.alert!=null?"会提醒":org.shengjing.core.AudioDiagnostics.reasonText(decision.reason);
    }
}
