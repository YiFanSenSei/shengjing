package org.shengjing.phone;

import android.app.Activity;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.content.pm.PackageManager;
import android.Manifest;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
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

abstract class PhoneScreen extends Activity {
    static final int INK=0xff102f30, GREEN=0xff075b53, PAPER=0xfff1f5f3;
    static final int MUTED=0xff415e5b, SOFT=0xffe0f2ed, WHITE=0xffffffff, WARNING=0xff8c410f;
    App app;
    LinearLayout layout;
    final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable tick=new Runnable(){public void run(){refresh();handler.postDelayed(this,1000);}};

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        app=(App)getApplication();
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(PAPER);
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
        int side=dp(Math.max(16,(getResources().getConfiguration().screenWidthDp-600)/2));
        layout.setPadding(side,dp(14),side,dp(28));
        scroll.addView(layout);
        setContentView(scroll);
    }
    int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    GradientDrawable shape(int color,int radius){
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(color);bg.setCornerRadius(dp(radius));return bg;
    }
    LinearLayout card(){
        return card(layout);
    }
    LinearLayout card(LinearLayout parent){
        LinearLayout box=new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16),dp(12),dp(16),dp(12));
        box.setBackground(shape(WHITE,20));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.setMargins(0,dp(8),0,dp(6));
        parent.addView(box,params);
        return box;
    }
    TextView text(LinearLayout parent,String value,int size){
        TextView view=new TextView(this);
        view.setText(value);view.setTextSize(Math.max(16,size));view.setTextColor(size<19?MUTED:INK);
        view.setLineSpacing(0,1.1f);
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
        Button b=new Button(this);b.setText(title);b.setAllCaps(false);b.setSingleLine(false);
        b.setTextSize(19);b.setMinHeight(dp(54));b.setTextColor(GREEN);
        b.setGravity(Gravity.CENTER);b.setPadding(dp(12),dp(10),dp(12),dp(10));
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3315584b),shape(SOFT,14),null));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.setMargins(0,dp(4),0,dp(4));
        parent.addView(b,p);b.setOnClickListener(v->action.run());return b;
    }
    void primary(Button b){
        b.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        b.setTextColor(WHITE);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44ffffff),shape(GREEN,14),null));
    }
    void navigation(LinearLayout parent,String title,int icon,Class<? extends Activity> target) {
        Button row=button(parent,title,()->go(target));
        row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        row.setTextColor(INK);
        row.setPadding(dp(4),dp(10),dp(4),dp(10));
        row.setCompoundDrawablePadding(dp(12));
        row.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,0,R.drawable.ic_next,0);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2215584b),shape(WHITE,12),null));
    }
    Switch toggle(LinearLayout parent,String label,boolean selected,CompoundButton.OnCheckedChangeListener action) {
        Switch view=new Switch(this);
        view.setText(label);
        view.setMinHeight(dp(56));
        view.setTextSize(19);
        view.setTextColor(INK);
        int[][] states={new int[]{android.R.attr.state_checked},new int[]{}};
        view.setThumbTintList(new ColorStateList(states,new int[]{GREEN,MUTED}));
        view.setTrackTintList(new ColorStateList(states,new int[]{0xff87cdbb,0xffc6d5d3}));
        view.setSingleLine(false);
        view.setSwitchPadding(dp(12));
        view.setChecked(selected);
        view.setOnCheckedChangeListener(action);
        parent.addView(view,new LinearLayout.LayoutParams(-1,-2));
        return view;
    }
    RadioButton option(RadioGroup group,String label,boolean selected) {
        RadioButton choice=new RadioButton(this);
        choice.setText(label);
        choice.setTextColor(INK);
        choice.setButtonTintList(ColorStateList.valueOf(GREEN));
        choice.setSingleLine(false);
        choice.setMinHeight(dp(52));
        choice.setTextSize(19);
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
    @Override protected void onResume(){super.onResume();tick.run();}
    @Override protected void onPause(){handler.removeCallbacks(tick);super.onPause();}
}
