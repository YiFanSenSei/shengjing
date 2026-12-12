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
    static final int INK=0xff102846, BLUE=0xff154f9d;
    static final int MUTED=0xff38516d, WHITE=0xffffffff, WARNING=0xff88370b;
    ScrollView scroller;
    boolean solid;
    private boolean reduceMotion,readable;
    // Pages such as the history rebuild their contents. Do not retain discarded rows.
    private final WeakHashMap<TextView,TypeSpec> typeSpecs=new WeakHashMap<>();
    private record TypeSpec(int sp,int targetDp) {}
    boolean largeType(){return getResources().getConfiguration().fontScale>1.24f;}
    boolean motionEnabled(){return Glass.motion(reduceMotion);}
    void appearance(){
        reduceMotion=app.store.visual("reduce_motion");
        boolean big=app.store.visual("readable");
        if(readable!=big){
            readable=big;
            typeSpecs.forEach(this::applyType);
        }
        boolean next=app.store.visual("opaque");
        if(solid!=next){
            solid=next;
            Glass.applyMaterial(scroller,solid);
        }
        if(!motionEnabled())Glass.settle(scroller);
    }
    App app;
    LinearLayout layout;
    final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable tick=new Runnable(){public void run(){refresh();handler.postDelayed(this,1000);}};

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        app=(App)getApplication();
        solid=app.store.visual("opaque");
        readable=app.store.visual("readable");
        reduceMotion=app.store.visual("reduce_motion");
        ScrollView scroll=scroller=new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackground(new Glass.Surface(this,Glass.CANVAS,0));
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        if(Build.VERSION.SDK_INT>=30){
            getWindow().setDecorFitsSystemWindows(false);
            scroll.setOnApplyWindowInsetsListener((v,insets)->{
                android.graphics.Insets edges=insets.getInsets(android.view.WindowInsets.Type.systemBars() |
                    android.view.WindowInsets.Type.displayCutout());
                v.setPadding(edges.left,edges.top,edges.right,edges.bottom);
                return insets;
            });
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        layout=new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int side=dp(Math.max(compact()?12:16,(getResources().getConfiguration().screenWidthDp-600)/2));
        layout.setPadding(side,dp(8),side,dp(28));
        scroll.addView(layout);
        setContentView(scroll);
        if(!(this instanceof MainActivity)) {
            Button back=button(layout,"返回",this::finish);
            back.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_back,0,0,0);
            back.setCompoundDrawablePadding(dp(3));
            back.setBackground(Glass.control(this,Glass.SHEET,28));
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
        box.setBackground(new Glass.Surface(this,Glass.SHEET,26));
        box.setElevation(dp(2));
        if(Build.VERSION.SDK_INT>=28){
            box.setOutlineAmbientShadowColor(0xff87a6d2);
            box.setOutlineSpotShadowColor(0xff6d8ebb);
        }
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.setMargins(0,dp(8),0,dp(6));
        parent.addView(box,params);
        return box;
    }
    TextView text(LinearLayout parent,String value,int size){
        TextView view=new TextView(this);
        view.setText(value);type(view,size);view.setTextColor(size<19?MUTED:INK);
        view.setLineSpacing(0,1.10f);
        view.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        view.setPadding(0,dp(5),0,dp(5));view.setTextIsSelectable(false);
        parent.addView(view);return view;
    }
    TextView heading(LinearLayout parent,String value,int size){
        TextView view=text(parent,value,size);
        view.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        if(Build.VERSION.SDK_INT>=28)view.setAccessibilityHeading(true);
        return view;
    }
    Button button(LinearLayout parent,String title,Runnable action){
        Button b=new Glass.Action(this);b.setText(title);b.setAllCaps(false);b.setSingleLine(false);
        type(b,18,52);
        b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},new int[]{MUTED,BLUE}));
        b.setBackgroundTintList(null);
        b.setGravity(Gravity.CENTER);b.setPadding(dp(12),dp(10),dp(12),dp(10));
        b.setStateListAnimator(null);
        b.setBackground(Glass.control(this,Glass.CONTROL,23));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.setMargins(0,dp(4),0,dp(4));
        parent.addView(b,p);b.setOnClickListener(v->action.run());return b;
    }
    void primary(Button b){
        b.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},new int[]{MUTED,WHITE}));
        b.setBackground(Glass.control(this,Glass.PRIMARY,30));
        type(b,typeSpecs.get(b).sp(),56);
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
                new int[]{0xff1557c4,0xff62738b});
        thumb.setColor(WHITE);
        thumb.setSize(dp(28),dp(28));
        // A matching rim keeps the white thumb visible on a white sheet.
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
    void go(Class<? extends Activity> screen){startActivity(new Intent(this,screen));}
    void toggleListening(){
        if(app.listening){startService(Alerts.listeningAction(this,"STOP"));return;}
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
        try{startForegroundService(new Intent(this,ListeningService.class));return true;}
        catch(RuntimeException e){
            app.status="无法启动监听，请检查权限后重试";
            Toast.makeText(this,app.status,Toast.LENGTH_LONG).show();
            return false;
        }
    }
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
            .putExtra(Settings.EXTRA_CHANNEL_ID,channel);
        try{startActivity(intent);}catch(ActivityNotFoundException e){systemSettings(true);}
    }
    void refresh(){}
    @Override protected void onResume(){super.onResume();appearance();tick.run();}
    @Override protected void onPause(){handler.removeCallbacks(tick);super.onPause();}
}
