package org.shengjing.phone;

import android.app.Activity;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.content.pm.PackageManager;
import android.Manifest;
import android.graphics.Typeface;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.net.Uri;
import android.view.View;
import android.view.Gravity;
import android.widget.*;
import java.util.WeakHashMap;

abstract class PhoneScreen extends Activity {
    static final int MUTED=0xff52615a, WHITE=0xffffffff;
    int INK=0xff162f28, BLUE=0xff15543f, WARNING=0xff933f14, muted=MUTED;
    boolean night,elder,hearing;
    private LinearLayout titleBar;
    private boolean changingTheme;
    int onAccent(){return night?0xff17160f:WHITE;}
    int paper(){return night?0xff101110:0xfffffcf6;}
    int soft(){return night?0xff353022:0xffe4eee3;}
    int divider(){return night?0xff494b45:0xffdedfd5;}
    int accentText(){return BLUE;}
    private boolean wantsNight(){
        if(!app.store.visual("follow_system"))return app.store.visual("high_contrast");
        return (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                ==android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }
    private void syncTheme(){
        if(changingTheme || isFinishing() || isDestroyed() || wantsNight()==night)return;
        changingTheme=true;
        recreate();
    }
    void contrastControl(LinearLayout parent){
        toggle(parent,"夜航 · 高对比度",night,(v,on)->{
            if(on==night)return;
            app.store.visual("follow_system",false);
            app.store.visual("high_contrast",on);
            if(systemMode!=null && systemMode.isChecked())systemMode.setChecked(false);
            syncTheme();
        });
    }
    private Switch systemMode;
    void followSystem(LinearLayout parent){
        systemMode=toggle(parent,"跟随系统深浅色",app.store.visual("follow_system"),(v,on)->{
            if(!on && app.store.visual("follow_system"))app.store.visual("high_contrast",night);
            app.store.visual("follow_system",on);
            syncTheme();
        });
        text(parent,"默认使用晴窗。手动切换夜航后不再跟随系统。",16);
    }
    private LinearLayout shell;
    private SectionBar sections;
    ScrollView scroller;
    boolean solid;
    private boolean reduceMotion,readable;
    // Pages such as the history rebuild their contents. Do not retain discarded rows.
    private final WeakHashMap<TextView,TypeSpec> typeSpecs=new WeakHashMap<>();
    private record TypeSpec(int sp,int targetDp) {}
    boolean largeType(){return getResources().getConfiguration().fontScale>1.24f;}
    boolean motionEnabled(){return Glass.motion(reduceMotion);}
    void appearance(){
        elder=app.store.visual("elder");
        hearing=app.store.visual("hearing");
        reduceMotion=elder || app.store.visual("reduce_motion");
        boolean big=elder || app.store.visual("readable");
        if(readable!=big){
            readable=big;
            typeSpecs.forEach(this::applyType);
        }
        boolean next=elder || app.store.visual("opaque");
        if(solid!=next){
            solid=next;
            Glass.applyMaterial(shell,solid);
        }
        if(!motionEnabled())Glass.settle(shell);
        if(sections!=null)sections.resize();
    }
    App app;
    LinearLayout layout;
    final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable tick=new Runnable(){public void run(){refresh();handler.postDelayed(this,1000);}};

    @Override protected void onCreate(Bundle state){
        app=(App)getApplication();
        night=wantsNight();
        setTheme(night?R.style.Night:R.style.Sunny);
        if(night){
            INK=0xfffffcf3;muted=0xffc4c5bc;BLUE=0xffffca55;WARNING=0xffffbe86;
        }
        super.onCreate(state);
        elder=app.store.visual("elder");
        hearing=app.store.visual("hearing");
        solid=elder || app.store.visual("opaque");
        readable=elder || app.store.visual("readable");
        reduceMotion=elder || app.store.visual("reduce_motion");
        shell=new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackground(new Glass.Surface(this,Glass.CANVAS,0));
        ScrollView scroll=scroller=new ScrollView(this);
        scroll.setFillViewport(true);
        if(Build.VERSION.SDK_INT>=31)scroll.setEdgeEffectColor(BLUE);
        if(Build.VERSION.SDK_INT>=29)getWindow().getDecorView().setForceDarkAllowed(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        if(Build.VERSION.SDK_INT>=30){
            getWindow().setDecorFitsSystemWindows(false);
            shell.setOnApplyWindowInsetsListener((v,insets)->{
                android.graphics.Insets edges=insets.getInsets(android.view.WindowInsets.Type.systemBars() |
                    android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.ime());
                v.setPadding(edges.left,edges.top,edges.right,edges.bottom);
                if(sections!=null)sections.setVisibility(insets.isVisible(android.view.WindowInsets.Type.ime())?View.GONE:View.VISIBLE);
                return insets;
            });
        }
        // API 26 supports dark navigation icons via the view flag. The theme attribute requires 27.
        getWindow().getDecorView().setSystemUiVisibility(night?0:
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        layout=new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int side=dp(Math.max(compact()?12:16,(getResources().getConfiguration().screenWidthDp-600)/2));
        layout.setPadding(side,dp(8),side,dp(28));
        scroll.addView(layout);
        shell.addView(scroll,new LinearLayout.LayoutParams(-1,0,1f));
        if(SectionBar.contains(this)){
            sections=new SectionBar(this);
            LinearLayout.LayoutParams bar=new LinearLayout.LayoutParams(-1,-2);
            shell.addView(sections,bar);
        }
        setContentView(shell);
        if(state!=null && state.containsKey("themeScroll")){
            int y=state.getInt("themeScroll");
            scroller.post(()->scroller.scrollTo(0,y));
        }
        if(!(this instanceof MainActivity)) {
            titleBar=new LinearLayout(this);
            titleBar.setGravity(Gravity.CENTER_VERTICAL);
            titleBar.setOrientation(compact()?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
            layout.addView(titleBar,new LinearLayout.LayoutParams(-1,-2));
            Button back=button(titleBar,"返回",this::finish);
            back.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_back,0,0,0);
            back.setCompoundDrawablePadding(dp(3));
            back.setBackground(Glass.control(this,Glass.ROW,16));
            back.setPadding(dp(2),dp(6),dp(9),dp(6));
            back.setMinWidth(dp(60));
            back.setMinimumWidth(dp(60));
            type(back,18,48);
            back.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        }
    }
    int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private boolean compact(){return largeType() || getResources().getConfiguration().screenWidthDp<=340;}

    // Store requested SP, never converted PX. Toggling twice must restore the exact
    // original sizes even when Android's nonlinear system font scaling is active.
    void type(TextView view,int sp){
        TypeSpec previous=typeSpecs.get(view);
        type(view,sp,previous==null ? 0 : previous.targetDp());
    }
    void type(TextView view,int sp,int targetDp){
        TypeSpec spec=new TypeSpec(sp,targetDp);
        typeSpecs.put(view,spec);
        applyType(view,spec);
    }
    private void applyType(TextView view,TypeSpec spec){
        view.setTextSize(Math.max(readable?20:16,spec.sp()));
        if(spec.targetDp()>0)view.setMinHeight(dp(readable?Math.max(60,spec.targetDp()):spec.targetDp()));
    }
    LinearLayout card(){
        return card(layout);
    }
    LinearLayout card(LinearLayout parent){
        LinearLayout box=new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int inset=dp(compact()?13:18);
        box.setPadding(inset,dp(13),inset,dp(14));
        box.setBackground(new Glass.Surface(this,Glass.SHEET,night?16:21));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.setMargins(0,dp(8),0,dp(6));
        parent.addView(box,params);
        return box;
    }
    TextView text(LinearLayout parent,String value,int size){
        TextView view=new TextView(this);
        view.setText(value);type(view,size);view.setTextColor(size<19?muted:INK);
        view.setCompoundDrawableTintList(ColorStateList.valueOf(BLUE));
        view.setLineSpacing(0,1.12f);
        view.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        view.setPadding(0,dp(5),0,dp(5));view.setTextIsSelectable(false);
        parent.addView(view);return view;
    }
    TextView heading(LinearLayout parent,String value,int size){
        boolean pageTitle=parent==layout && titleBar!=null && titleBar.getChildCount()==1
                && size>=26 && layout.getChildCount()==1;
        TextView view=text(pageTitle?titleBar:parent,value,size);
        if(pageTitle && !compact()){
            view.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1f));
            view.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            view.setPadding(dp(6),dp(5),0,dp(5));
            type(view,24);
        }
        view.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        if(Build.VERSION.SDK_INT>=28)view.setAccessibilityHeading(true);
        return view;
    }
    Button button(LinearLayout parent,String title,Runnable action){
        Button b=new Glass.Action(this);b.setText(title);b.setAllCaps(false);b.setSingleLine(false);
        type(b,18,52);
        b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},new int[]{muted,BLUE}));
        b.setCompoundDrawableTintList(ColorStateList.valueOf(BLUE));
        b.setBackgroundTintList(null);
        b.setGravity(Gravity.CENTER);b.setPadding(dp(12),dp(10),dp(12),dp(10));
        b.setStateListAnimator(null);
        b.setBackground(Glass.control(this,Glass.CONTROL,night?13:16));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.setMargins(0,dp(4),0,dp(4));
        parent.addView(b,p);b.setOnClickListener(v->action.run());return b;
    }
    void primary(Button b){
        b.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},new int[]{muted,onAccent()}));
        b.setBackground(Glass.control(this,Glass.PRIMARY,night?15:19));
        b.setCompoundDrawableTintList(b.getTextColors());
        type(b,typeSpecs.get(b).sp(),56);
    }
    // Animate only the incoming content, never its measured height or the scroll position.
    // The prompt for a timed recording has to be readable immediately.
    void revealContent(View target){
        if(target==null || target instanceof Button || !target.isAttachedToWindow())return;
        target.animate().cancel();
        boolean label=target instanceof TextView;
        boolean run=motionEnabled() && target.getWindowVisibility()==View.VISIBLE;
        target.setTranslationY(run?dp(6):0);
        if(label)target.setAlpha(run?.82f:1f);
        if(!run)return;
        if(label)target.animate().alpha(1);
        target.animate().translationY(0).setDuration(190).setInterpolator(Glass.EASE).start();
    }
    void fieldStyle(EditText input){
        input.setBackground(new Glass.Surface(this,Glass.FIELD,16));
        input.setTextColor(INK);
        input.setHintTextColor(muted);
        input.setHighlightColor(night?0x66ffca55:0x4015543f);
        input.setPadding(dp(14),dp(13),dp(14),dp(13));
        input.setMinHeight(dp(54));
    }
    void mark(TextView label,int icon){
        label.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,0,0,0);
        label.setCompoundDrawableTintList(ColorStateList.valueOf(BLUE));
        label.setCompoundDrawablePadding(dp(10));
    }
    void navigation(LinearLayout parent,String title,int icon,Class<? extends Activity> target) {
        linkStyle(button(parent,title,()->go(target)),icon);
    }
    void linkStyle(Button row,int icon){
        row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        row.setTextColor(INK);
        row.setPadding(dp(4),dp(10),dp(4),dp(10));
        row.setCompoundDrawablePadding(dp(12));
        row.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,0,R.drawable.ic_next,0);
        row.setBackground(Glass.control(this,Glass.ROW,18));
    }
    Switch toggle(LinearLayout parent,String label,boolean selected,CompoundButton.OnCheckedChangeListener action) {
        Switch view=new Switch(this);
        view.setText(label);
        type(view,19,56);
        view.setTextColor(INK);
        // Platform switch drawables can attenuate the tint twice. Give the moving
        // thumb a solid high-contrast track, keeping Switch's checked semantics.
        view.setThumbTintList(null);
        view.setTrackTintList(null);
        view.setSwitchMinWidth(dp(52));
        view.setSplitTrack(false);
        android.graphics.drawable.GradientDrawable thumb=new android.graphics.drawable.GradientDrawable();
        thumb.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        ColorStateList rail=new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},
                new int[]{BLUE,night?0xffb6bcb3:0xff707c75});
        thumb.setColor(onAccent());
        thumb.setSize(dp(28),dp(28));
        // A matching rim keeps the thumb visible against the page.
        // An InsetDrawable would also shrink Switch's track via its optical insets.
        thumb.setStroke(dp(3),rail);
        view.setThumbDrawable(thumb);
        android.graphics.drawable.GradientDrawable track=new android.graphics.drawable.GradientDrawable();
        track.setCornerRadius(dp(16));
        track.setSize(dp(52),dp(28));
        track.setColor(rail);
        view.setTrackDrawable(track);
        view.setSingleLine(false);
        view.setSwitchPadding(dp(12));
        view.setChecked(selected);
        view.setOnCheckedChangeListener((control,value)->{
            action.onCheckedChanged(control,value);
            if(!motionEnabled())control.jumpDrawablesToCurrentState();
        });
        parent.addView(view,new LinearLayout.LayoutParams(-1,-2));
        return view;
    }
    RadioButton option(RadioGroup group,String label,boolean selected) {
        RadioButton choice=new RadioButton(this);
        choice.setText(label);
        choice.setTextColor(INK);
        choice.setButtonTintList(ColorStateList.valueOf(BLUE));
        choice.setSingleLine(false);
        type(choice,19,52);
        choice.setId(View.generateViewId());
        group.addView(choice,new RadioGroup.LayoutParams(-1,-2));
        choice.setChecked(selected);
        return choice;
    }
    void show(TextView view,String value){if(!value.contentEquals(view.getText()))view.setText(value);}
    @SuppressWarnings("deprecation")
    void go(Class<? extends Activity> screen){
        Intent intent=new Intent(this,screen);
        if(screen==MainActivity.class)intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        else if(SectionBar.contains(this) && SectionBar.contains(screen))
            intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        startActivity(intent);
        if(motionEnabled() && SectionBar.contains(screen) && sections!=null)
            overridePendingTransition(R.anim.page_tab_in,R.anim.page_tab_out);
    }
    @SuppressWarnings("deprecation")
    @Override public void startActivityForResult(Intent intent,int request,Bundle options){
        super.startActivityForResult(intent,request,options);
        if(options!=null || intent.getComponent()==null ||
                !getPackageName().equals(intent.getComponent().getPackageName()))return;
        if(motionEnabled())overridePendingTransition(R.anim.page_enter,R.anim.page_leave);
        else overridePendingTransition(0,0);
    }
    @SuppressWarnings("deprecation")
    @Override public void finish(){
        super.finish();
        if(!motionEnabled())overridePendingTransition(0,0);
        else if(sections!=null)overridePendingTransition(R.anim.page_tab_in,R.anim.page_tab_out);
        else overridePendingTransition(R.anim.page_back,R.anim.page_close);
    }
    void toggleListening(){
        if(app.listening){
            if(startService(Alerts.listeningAction(this,"STOP"))!=null)listeningRequested(false);
            return;
        }
        if(!microphone() || !notifications()){
            startActivity(new Intent(this,SetupActivity.class).putExtra(SetupActivity.START_REQUEST,true));
            return;
        }
        requestListening();
        refresh();
    }
    boolean requestListening(){
        if(app.listening)return true;
        if(!microphone() || !notifications())return false;
        ListeningHealth health=new ListeningHealth(app);
        if(health.noDelivery()){
            long session=app.audioSession;
            new android.app.AlertDialog.Builder(this).setTitle("当前没有可用的声音提醒")
                    .setMessage(health.detail+"继续会使用麦克风，可在本机学习声音。开启提醒后才能收到后续通知。")
                    .setPositiveButton("检查设置",(d,i)->{
                        if(health.quiet || health.enabled.isEmpty())go(OptionsActivity.class);
                        else systemSettings(true);
                    })
                    .setNeutralButton("继续收音",(d,i)->{
                        if(isFinishing() || isDestroyed() || app.audioSession!=session)return;
                        if(startRecorder() && this instanceof SetupActivity)finish();
                    }).setNegativeButton("取消",null).show();
            return false;
        }
        return startRecorder();
    }
    private boolean startRecorder(){
        if(app.listening || !microphone() || !notifications())return false;
        try{
            if(startForegroundService(new Intent(this,ListeningService.class))==null)return false;
            listeningRequested(true);
            return true;
        }
        catch(RuntimeException e){
            app.status="无法启动监听，请检查权限后重试";
            Toast.makeText(this,app.status,Toast.LENGTH_LONG).show();
            return false;
        }
    }
    // Called only after an actual request, including one made through the consent dialog.
    void listeningRequested(boolean start){}
    boolean microphone(){return checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED;}
    boolean notifications(){return getSystemService(android.app.NotificationManager.class).areNotificationsEnabled()
        && (Build.VERSION.SDK_INT<33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED);}
    void systemSettings(boolean notification){
        Intent intent=notification?new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName())
            :new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName()));
        try{startActivity(intent);}catch(ActivityNotFoundException e){Toast.makeText(this,"请在系统设置中打开声境的应用详情",Toast.LENGTH_LONG).show();}
    }
    void channelSettings(String channel){
        Intent intent=new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName())
            .putExtra(Settings.EXTRA_CHANNEL_ID,TouchSignals.resolve(this,channel));
        try{startActivity(intent);}catch(ActivityNotFoundException e){systemSettings(true);}
    }
    void privacy(){
        android.widget.ScrollView scroll=new android.widget.ScrollView(this);
        LinearLayout body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20),dp(8),dp(20),dp(12));
        scroll.addView(body);
        heading(body,"麦克风与通知",20);
        text(body,"监听时在本机识别声音，锁屏后也可能继续收音。暂停提醒仍在收音，请在首页点“停止监听”关闭麦克风。",17);
        text(body,"手机通知可同步到手表。每类声音只保留最近一次手表核对的时间、节奏设置标记和你的选择，可在手表测试页清除。连接辅助设备时，蓝牙默认传三类声音分数和时效，可选同步已看到回执，仅对本次连接有效。不传录音。可在“连接辅助设备”里断开。",17);
        text(body,"“刚才没提醒”只查看近 30 秒的线索，不写入文件。家人协助只在这台设备进行，退出协助前可放弃草稿。",17);
        button(body,"管理系统权限",()->systemSettings(false));
        heading(body,"本机保存的数据",20);
        text(body,"保留最近 100 条提醒。在记录页点“清空全部提醒记录”也会删除反馈、家庭习惯和来访偏好，并结束助手任务。",17);
        button(body,"管理提醒记录",()->go(HistoryActivity.class));
        text(body,"你确认记住的家庭习惯可在“家庭助手”逐类忘记。保存过的声音特征需在“学习家里的声音”中单独删除。",17);
        text(body,"常用组合学习默认关闭。开启后只在本机保留最近 12 次主动安排的居家组合和时长，可撤回、清空或关闭。",17);
        button(body,"管理声音特征",()->go(SoundLearningActivity.class));
        heading(body,"家庭计划",20);
        text(body,"分享预约文字时只在本机提取，保存后只保留类别、时间和提醒状态。重启后恢复预约提醒，不开启麦克风。可在“来访预约”中删除。",17);
        button(body,"管理来访预约",()->go(AppointmentActivity.class));
        if(AppFiling.read(this).direct()){
            text(body,"点“发送给 DeepSeek 规划”时，声境会把本次文字、正在等的任务类别和相关声音线索类别转给 DeepSeek 生成草稿。请先删去个人信息。录音、提醒记录和家庭习惯不上传。",17);
            text(body,"草稿由你确认后才开始。返回本机或离开页面会取消等待，已发送的内容无法撤回。点“仅用本机规划”不会发送。",17);
        } else if(BuildConfig.CLOUD_PLANS){
            text(body,"检查团队邀请码时，只向你核对的服务地址发送邀请码，不发送任务，不调用模型。",17);
            text(body,"默认在本机规划。每次点“同意并发送这一次”，才会将核对的原句、任务类别和场景线索发给所选服务。真实规划会经配对电脑或团队服务转交校内模型服务或 DeepSeek，以发送前显示的名称为准。不上传录音、提醒记录或家庭习惯。",17);
            text(body,"发送前可点“返回本机规划”取消。已经发出的内容无法撤回。下次仍需单独同意。",17);
            if(PhonePair.enabled()) text(body,"在“家庭助手”点“忘记电脑配对”可移除临时连接信息。",17);
        } else text(body,"此版本只在本机规划，不联网发送任务。",17);
        button(body,"查看家庭助手与习惯",()->go(HomeActivity.class));
        new android.app.AlertDialog.Builder(this).setTitle("隐私与数据管理").setView(scroll)
                .setPositiveButton("关闭",null).show();
    }

    void refresh(){}
    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);
        if(changingTheme)state.putInt("themeScroll",scroller.getScrollY());
    }
    @Override protected void onResume(){
        super.onResume();
        syncTheme();
        if(changingTheme)return;
        appearance();
        tick.run();
    }
    @Override protected void onPause(){handler.removeCallbacks(tick);super.onPause();}
}
