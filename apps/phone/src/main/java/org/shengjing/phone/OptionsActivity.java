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
        text(layout,"使用场景（手动选择，自动执行对应规则）",20);
        RadioGroup scenes=new RadioGroup(this);layout.addView(scenes);
        for(Policy.Scene scene:Policy.Scene.values()) {
            RadioButton choice=new RadioButton(this);choice.setText(scene.title);choice.setId(android.view.View.generateViewId());scenes.addView(choice);
            choice.setChecked(app.policy.getScene()==scene);
            choice.setOnCheckedChangeListener((view,checked)-> {
                if(checked) { app.policy.setScene(scene);app.saveSettings();updateSceneRules(); }
            });
        }
        sceneRules=text(layout,"",16);updateSceneRules();
        Switch visitors=new Switch(this);
        visitors.setText("学习时等人来访（敲门间隔 30 秒）");
        visitors.setChecked(app.policy.isExpectingVisitors());
        layout.addView(visitors);
        visitors.setOnCheckedChangeListener((view,on)->{
            app.policy.setExpectingVisitors(on);app.saveSettings();updateSceneRules();
        });
        text(layout,"开启后，学习时更容易收到下一次敲门，也可能再次提示同一位来客。已采纳的少提醒偏好优先生效。",16);
        button(layout,"比较两次来访会怎样提醒",this::previewKnocks);
        Switch enhanced=new Switch(this); enhanced.setText("敲门 / 闹钟增强模式（试验）");layout.addView(enhanced);
        enhanced.setChecked(app.policy.isEnhanced());
        enhanced.setOnCheckedChangeListener((button,on)->{app.policy.setEnhanced(on);app.saveSettings();});
        text(layout,"增强模式更容易触发提醒，也可能增加误报。场景、增强模式、关注类别和暂停状态会保存在本机。单窗口门铃阈值为 0.60。",14);
        quiet=new Switch(this); quiet.setText("暂停真实声音提醒（监听仍继续）"); layout.addView(quiet);
        quiet.setChecked(app.policy.isQuiet());
        quiet.setOnCheckedChangeListener((b,on)->app.setQuiet(on));
        Switch temporal=new Switch(this);
        temporal.setText("门铃与敲门多窗口识别（试验）");
        temporal.setChecked(app.policy.isTemporal());
        layout.addView(temporal);
        temporal.setOnCheckedChangeListener((button,on)->{app.policy.setTemporal(on);app.saveSettings();});
        text(layout,"也能识别紧接的两下敲击。遇到相似铃声时，会振动并显示“铃声待确认”；若随后出现持续清晰的闹钟，可再提醒一次。键盘、锤击等仍可能误报。",16);
        for(Policy.Kind k:Policy.Kind.values()) {
            Switch enabled=new Switch(this); enabled.setText("关注："+k.title); enabled.setChecked(app.policy.isEnabled(k)); layout.addView(enabled);
            enabled.setOnCheckedChangeListener((b,on)->{app.policy.setEnabled(k,on);app.saveSettings();});
        }
        button(layout,"返回首页",this::finish);
        for(int i=0;i<layout.getChildCount();i++){
            if(layout.getChildAt(i) instanceof Switch toggle){
                toggle.setMinHeight(dp(52));toggle.setTextSize(18);toggle.setSingleLine(false);
            }
        }
        for(int i=0;i<scenes.getChildCount();i++){
            RadioButton choice=(RadioButton)scenes.getChildAt(i);
            choice.setMinHeight(dp(48));choice.setTextSize(18);
        }
    }
    private void updateSceneRules() {
        if(sceneRules==null) return;
        StringBuilder rules = new StringBuilder("两次同类提醒的最短间隔");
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
        text(body,"从第一次敲门起计时。以下演练假设每次敲门的模型分数都是 0.80，来客身份由演练指定。",16);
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
