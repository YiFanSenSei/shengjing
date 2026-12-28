package org.shengjing.phone;

import android.app.Activity;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.content.pm.PackageManager;
import android.Manifest;
import android.graphics.Typeface;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RotateDrawable;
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
    static final int MUTED=0xff5c606b, WHITE=0xffffffff;
    int INK=0xff17191e, BLUE=Glass.DAY_TINT, WARNING=0xffa23516, muted=MUTED;
    boolean night,elder,hearing;
    private LinearLayout titleBar;
    private boolean changingTheme;
    int onAccent(){return night?0xff171615:WHITE;}
    int paper(){return Glass.canvas(night);}
    int soft(){return Glass.soft(night);}
    int divider(){return night?0xff49494e:0xffd8d9df;}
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
            INK=WHITE;muted=0xffc6c6ce;BLUE=Glass.NIGHT_TINT;WARNING=0xffffbc8a;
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
            int inset=dp(Math.max(compact()?8:12,(getResources().getConfiguration().screenWidthDp-600)/2));
            bar.setMargins(inset,dp(5),inset,dp(compact()?5:10));
            shell.addView(sections,bar);
        }
        setContentView(shell);
        if(state!=null && state.containsKey("themeScroll")){
            int y=state.getInt("themeScroll");
            scroller.post(()->scroller.scrollTo(0,y));
        }
        if(sections==null) {
            titleBar=new LinearLayout(this);
            titleBar.setGravity(Gravity.CENTER_VERTICAL);
            titleBar.setOrientation(compact()?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
            layout.addView(titleBar,new LinearLayout.LayoutParams(-1,-2));
            Button back=button(titleBar,"返回",this::finish);
            back.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_back,0,0,0);
            back.setCompoundDrawablePadding(dp(3));
            back.setBackground(Glass.control(this,Glass.ROW,24));
            back.setPadding(0,dp(6),dp(6),dp(6));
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
    // Inset separators follow the actual visible rows, even when a setting hides siblings.
    // Draw instead of inserting views: several screens reconcile children by position.
    private final class Group extends LinearLayout {
        private final Paint separator=new Paint();
        Group(){
            super(PhoneScreen.this);
            separator.setColor(divider());
        }
        @Override protected void dispatchDraw(Canvas canvas){
            super.dispatchDraw(canvas);
            View previous=null;
            for(int i=0;i<getChildCount();i++){
                View child=getChildAt(i);
                if(child.getVisibility()==GONE)continue;
                boolean row=child instanceof Switch || child instanceof Glass.Action action && action.listRow;
                if(row && previous!=null){
                    int y=(previous.getBottom()+child.getTop())/2;
                    TextView label=(TextView)child;
                    int start=label.getCompoundPaddingStart();
                    boolean rtl=getLayoutDirection()==LAYOUT_DIRECTION_RTL;
                    canvas.drawRect(child.getLeft()+(rtl?0:start),y,child.getRight()-(rtl?start:0),
                            y+Math.max(1,dp(1)/2),separator);
                }
                previous=row?child:null;
            }
        }
    }
    LinearLayout card(){
        return card(layout);
    }
    LinearLayout card(LinearLayout parent){
        LinearLayout box=new Group();
        box.setOrientation(LinearLayout.VERTICAL);
        int inset=dp(compact()?12:16);
        box.setPadding(inset,dp(11),inset,dp(12));
        box.setBackground(new Glass.Surface(this,Glass.SHEET,20));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.setMargins(0,dp(8),0,dp(8));
        parent.addView(box,params);
        return box;
    }
    TextView text(LinearLayout parent,String value,int size){
        TextView view=new TextView(this);
        view.setText(value);type(view,size);view.setTextColor(size<19?muted:INK);
        view.setCompoundDrawableTintList(ColorStateList.valueOf(BLUE));
        view.setLineSpacing(0,1.10f);
        view.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        view.setPadding(0,dp(5),0,dp(5));view.setTextIsSelectable(false);
        parent.addView(view);return view;
    }
    TextView heading(LinearLayout parent,String value,int size){
        boolean pageTitle=parent==layout && titleBar!=null && titleBar.getChildCount()==1
                && size>=26 && layout.getChildCount()==1;
        TextView view=text(pageTitle?titleBar:parent,value,size);
        if(parent==layout && sections!=null && layout.getChildCount()==1 && size>=26){
            type(view,compact()?28:34);
            view.setPadding(dp(2),dp(7),0,dp(8));
        }
        if(pageTitle && !compact()){
            view.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1f));
            view.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            view.setPadding(dp(6),dp(5),0,dp(5));
            type(view,21);
        }
        view.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        if(Build.VERSION.SDK_INT>=29)view.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        if(Build.VERSION.SDK_INT>=28)view.setAccessibilityHeading(true);
        return view;
    }
    Button button(LinearLayout parent,String title,Runnable action){
        Button b=new Glass.Action(this);b.setText(title);b.setAllCaps(false);b.setSingleLine(false);
        type(b,17,50);
        b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},new int[]{muted,BLUE}));
        b.setCompoundDrawableTintList(ColorStateList.valueOf(BLUE));
        b.setBackgroundTintList(null);
        b.setGravity(Gravity.CENTER);b.setPadding(dp(12),dp(10),dp(12),dp(10));
        b.setStateListAnimator(null);
        b.setLetterSpacing(0);
        if(Build.VERSION.SDK_INT>=29)b.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        b.setBackground(Glass.control(this,Glass.CONTROL,25));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.setMargins(0,dp(4),0,dp(4));
        parent.addView(b,p);b.setOnClickListener(v->action.run());return b;
    }
    void primary(Button b){
        prominence(b,true);
    }
    void prominence(Button b,boolean primary){
        b.setTypeface(Typeface.DEFAULT,primary?Typeface.BOLD:Typeface.NORMAL);
        b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},
                new int[]{muted,primary?onAccent():BLUE}));
        b.setBackground(Glass.control(this,primary?Glass.PRIMARY:Glass.CONTROL,28));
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
        input.setBackground(new Glass.Surface(this,Glass.FIELD,14));
        input.setTextColor(INK);
        input.setHintTextColor(muted);
        input.setHighlightColor(night?0x66ffd16a:0x40006b64);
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
        if(row instanceof Glass.Action action)action.listRow=true;
        row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        row.setTextColor(INK);
        row.setPadding(0,dp(9),0,dp(9));
        row.setCompoundDrawablePadding(dp(11));
        row.setCompoundDrawableTintList(null);
        Drawable glyph=icon==0?null:getDrawable(icon).mutate();
        if(glyph!=null){
            glyph.setColorFilter(new PorterDuffColorFilter(BLUE,PorterDuff.Mode.SRC_IN));
            glyph.setBounds(0,0,dp(24),dp(24));
        }
        row.setCompoundDrawablesRelative(glyph,null,chevron(),null);
        row.setBackground(Glass.control(this,Glass.ROW,13));
        type(row,17,52);
        if(row.getLayoutParams() instanceof LinearLayout.LayoutParams lp)lp.setMargins(0,0,0,0);
    }
    // A row that reveals content stays in place. Its arrow points down while open.
    void disclosure(Button row,boolean expanded){
        Drawable[] icons=row.getCompoundDrawablesRelative();
        RotateDrawable arrow;
        if(icons[2] instanceof RotateDrawable existing)arrow=existing;
        else{
            arrow=new RotateDrawable();
            arrow.setDrawable(icons[2]);
            arrow.setFromDegrees(0);
            arrow.setToDegrees(90);
            arrow.setBounds(0,0,dp(18),dp(18));
            row.setCompoundDrawablesRelative(icons[0],null,arrow,null);
        }
        arrow.setLevel(expanded?10_000:0);
        if(Build.VERSION.SDK_INT>=30){
            String state=expanded?"已展开":"已收起";
            if(!state.equals(row.getStateDescription()))row.setStateDescription(state);
        }
    }
    private Drawable chevron(){
        Drawable next=getDrawable(R.drawable.ic_next).mutate();
        next.setColorFilter(new PorterDuffColorFilter(muted,PorterDuff.Mode.SRC_IN));
        next.setBounds(0,0,dp(18),dp(18));
        return next;
    }
    // Settings rows: keep one real Button with its full label and a decorative symbol.
    void settingsRow(LinearLayout parent,String title,int icon,int color,Runnable open){
        Button row=button(parent,title,open);
        linkStyle(row,0);
        if(!largeType()){
            Drawable badge=AssistantUi.tile(this,icon,color,WHITE,30,8,4);
            row.setCompoundDrawablesRelative(badge,null,row.getCompoundDrawablesRelative()[2],null);
        }
    }
    Switch toggle(LinearLayout parent,String label,boolean selected,CompoundButton.OnCheckedChangeListener action) {
        Switch view=new Switch(this);
        view.setText(label);
        type(view,17,52);
        view.setTextColor(INK);
        // Platform switch drawables can attenuate the tint twice. Give the moving
        // thumb a solid high-contrast track, keeping Switch's checked semantics.
        view.setThumbTintList(null);
        view.setTrackTintList(null);
        view.setSwitchMinWidth(dp(54));
        view.setSplitTrack(false);
        android.graphics.drawable.GradientDrawable thumb=new android.graphics.drawable.GradientDrawable();
        thumb.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        ColorStateList rail=new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},
                new int[]{BLUE,night?0xffb6b6bf:0xff797c85});
        thumb.setColor(onAccent());
        thumb.setSize(dp(30),dp(30));
        // A matching rim keeps the thumb visible against the page.
        // An InsetDrawable would also shrink Switch's track via its optical insets.
        thumb.setStroke(dp(2),rail);
        view.setThumbDrawable(thumb);
        android.graphics.drawable.GradientDrawable track=new android.graphics.drawable.GradientDrawable();
        track.setCornerRadius(dp(16));
        track.setSize(dp(54),dp(30));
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
        type(choice,17,52);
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
        try{startActivity(intent);}catch(ActivityNotFoundException e){Toast.makeText(this,"请在系统设置中打开知更的应用详情",Toast.LENGTH_LONG).show();}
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
            text(body,"点“发送给 DeepSeek 规划”时，知更会把本次文字、正在等的任务类别和相关声音线索类别转给 DeepSeek 生成草稿。请先删去个人信息。录音、提醒记录和家庭习惯不上传。",17);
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
