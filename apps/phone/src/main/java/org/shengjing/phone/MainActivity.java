package org.shengjing.phone;

import android.app.NotificationManager;
import android.content.Intent;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RotateDrawable;
import android.view.Gravity;
import android.widget.ImageButton;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.DateFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.EnumMap;
import java.util.StringJoiner;
import org.shengjing.core.EventHistory;
import org.shengjing.core.HomeAgent;
import org.shengjing.core.ListeningConditions.Hint;
import org.shengjing.core.Policy;

public final class MainActivity extends PhoneScreen {
    private static final DateTimeFormatter HOUR=DateTimeFormatter.ofPattern("HH:mm");
    private Button assistant,houseButton,moreVisits;
    private LinearLayout visitOptions,activeVisit,pauseControls;
    private HomeTaskRows taskRows;
    private RotateDrawable visitChevron;
    private boolean visitsExpanded,openingVisits,composeHome;
    private long nextWatchRead;
    private String lastWatchSummary;
    private TextView homeStatus, placementText;
    private Button pendingList, hidePlacement, checkInput;
    private TextView status, mode, latest, watch, waitTitle, waitHint;
    private Button listen, history, setup, recovery, quiet, detail, acknowledge, waitAction, notificationsHelp;
    private Button chooseSounds,ringHelp,interruptionHelp,statusHelp,accessStart;
    private ImageButton settings;
    private TextView pauseNotice;
    private final EnumMap<Policy.Kind,Button> channelHelp=new EnumMap<>(Policy.Kind.class);
    private long displayedRevision=-1;
    private long refreshRecentAt=Long.MAX_VALUE;
    java.util.function.LongSupplier wallTime=System::currentTimeMillis;
    private Button timed;
    private long displayedId=-1;
    private boolean showingWait;
    private long displayedWaitId;
    private SoundLens lens;
    private FrameLayout panorama;
    private LinearLayout foreground,hero,signal,houseTitle,pauseSlot,pauseFooter,pauseGroup,monitor;
    private int panelMode=-1, titleStyle=-1;
    private static final int PLAIN=0, WAVE=1, WINDOW=2;
    private LinearLayout recent,arrival,house,priority,usual,placement,shortcuts;
    private TextView deliveryHint, latestMeta, recentTitle;
    private boolean pendingReminder, promotedHouse;
    private final java.util.function.DoubleConsumer onLevel=dbfs->lens.level(dbfs);
    private Boolean wasListening, wasEnabled;
    private long shownSession;
    private Boolean requestedListening;
    private long requestDeadline,acceptNextTapAt;
    private final Runnable checkRequest=this::refresh;
    private final Runnable scrollVisits=this::revealVisits;
    private boolean displayedQuiet;
    private long shownPauseRevision,shownPauseSession;

    @Override protected void onResume(){
        displayedRevision=-1; // Recheck age after returning from the lock screen.
        nextWatchRead=0;
        super.onResume();
        app.levelListener=onLevel;
        lens.invalidate();
    }

    @Override protected void onPause(){
        if(app.levelListener==onLevel)app.levelListener=null;
        lens.rest();
        settleEntry(recent);
        settleEntry(status);
        openingVisits=false;
        handler.removeCallbacks(checkRequest);
        scroller.removeCallbacks(scrollVisits);
        settleEntry(visitOptions);
        super.onPause();
    }

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        int gutter=layout.getPaddingLeft();
        layout.setPadding(gutter,0,gutter,dp(28));
        layout.setClipToPadding(false);
        panorama=new FrameLayout(this);
        // Cancel only the handset gutter. On a large tablet retain the page's reading width.
        int bleed=Math.min(gutter,dp(24));
        var panel=new LinearLayout.LayoutParams(-1,-2);
        panel.setMargins(-bleed,0,-bleed,0);
        layout.addView(panorama,panel);
        foreground=new LinearLayout(this);
        foreground.setOrientation(LinearLayout.VERTICAL);
        int side=bleed+dp(largeType()?0:5);
        foreground.setPadding(side,0,side,0);
        panorama.addView(foreground,new FrameLayout.LayoutParams(-1,-2));
        buildHeader();
        priority=stack(foreground);
        buildMonitor();
        activeVisit=stack(layout);
        usual=stack(layout);
        house=stack(usual);
        houseTitle=stack(house);
        houseTitle.setGravity(Gravity.CENTER_VERTICAL);
        homeStatus=heading(houseTitle,"",night?23:21);
        homeStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        houseButton=button(houseTitle,"一句话安排",this::openHome);
        houseButton.setCompoundDrawablePadding(dp(6));
        if(!largeType())houseButton.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_helper_spark,0,0,0);
        houseButton.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->centerIcon(houseButton));
        taskRows=new HomeTaskRows(this,house);
        recent=card(usual);
        recentTitle=heading(recent,"最近提醒",night?23:21);
        latest=text(recent,"",19);
        latestMeta=text(recent,"",16);
        latest.setCompoundDrawablePadding(dp(10));
        latest.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        acknowledge=button(recent,"已看到",()->sendBroadcast(new Intent(this,FeedbackReceiver.class)
            .setAction("ACK").putExtra("id",displayedId)));
        primary(acknowledge);
        pendingList=button(recent,"查看待反馈提醒",()->startActivity(
                new Intent(this,HistoryActivity.class).putExtra(HistoryActivity.PENDING_ONLY,true)));
        detail=button(recent,"查看这条提醒",()->startActivity(new Intent(this,HistoryActivity.class)
            .putExtra("eventId",displayedId)));
        linkStyle(detail,0);
        pauseFooter=stack(layout);
        LinearLayout tools=card();
        moreVisits=button(tools,"更多来访安排",this::toggleVisits);
        linkStyle(moreVisits,R.drawable.ic_door);
        visitChevron=new RotateDrawable();
        visitChevron.setDrawable(getDrawable(R.drawable.ic_next));
        visitChevron.setFromDegrees(90);
        visitChevron.setToDegrees(270);
        moreVisits.setCompoundDrawablesRelativeWithIntrinsicBounds(
                getDrawable(R.drawable.ic_door),null,visitChevron,null);
        visitOptions=new LinearLayout(this);
        visitOptions.setOrientation(LinearLayout.VERTICAL);
        tools.addView(visitOptions,new LinearLayout.LayoutParams(-1,-2));
        visitOptions.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(!openingVisits)return;
            scroller.removeCallbacks(scrollVisits);
            scroller.post(scrollVisits);
        });
        navigation(visitOptions,"来访预约",R.drawable.ic_door,AppointmentActivity.class);
        arrival=card(visitOptions);
        waitTitle=titled(arrival,"等人来访",22,R.drawable.ic_door);
        waitHint=text(arrival,"",17);
        assistant=button(arrival,"来访助手",()->go(VisitActivity.class));
        primary(assistant);
        waitAction=button(arrival,"等候 30 分钟",this::toggleWait);
        history=button(tools,"查看提醒记录与反馈",()->go(HistoryActivity.class));
        linkStyle(history,R.drawable.ic_history);
        navigation(tools,"刚才没提醒？",R.drawable.ic_bell,MissedActivity.class);
        LinearLayout devices=card();
        heading(devices,"设备与提醒",21);
        watch=text(devices,"",17);
        setup=button(devices,"设置权限与手表",()->go(SetupActivity.class));
        linkStyle(setup,R.drawable.ic_watch);
        navigation(devices,"显示模式与振动练习",R.drawable.ic_watch,AccessActivity.class);
        navigation(devices,"场景与提醒设置",R.drawable.ic_tune,OptionsActivity.class);
        shortcuts=new LinearLayout(this);
        shortcuts.setOrientation(LinearLayout.VERTICAL);
        devices.addView(shortcuts,new LinearLayout.LayoutParams(-1,-2));
        navigation(shortcuts,"学习家里的声音",R.drawable.ic_sound,SoundLearningActivity.class);
        navigation(shortcuts,"连接辅助设备",R.drawable.ic_devices,CompanionActivity.class);
        text(layout,"声音在本机识别，不保存录音。知更不能替代紧急报警设备。",16);
        button(layout,"隐私与数据管理",this::privacy);
        button(layout,"诊断与测试工具",()->go(DiagnosticsActivity.class));
    }

    @SuppressWarnings("deprecation")
    private void openHome(){
        if(!composeHome || app.home.count()>0){
            go(HomeActivity.class);
            return;
        }
        startActivity(new Intent(this,HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra("composeHome",true));
        if(motionEnabled())overridePendingTransition(R.anim.page_tab_in,R.anim.page_tab_out);
    }

    private LinearLayout stack(LinearLayout parent){
        LinearLayout group=new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        parent.addView(group,new LinearLayout.LayoutParams(-1,-2));
        return group;
    }

    // Keep the real sound above any simultaneous suggestion, including at 200% font size.
    private void arrangeCards(){
        place(recent,pendingReminder?priority:usual,pendingReminder);
        place(house,promotedHouse?priority:usual,!promotedHouse);
    }

    private void place(LinearLayout card,LinearLayout target,boolean first){
        if(card.getParent()==target)return;
        View focus=card.findFocus();
        ((LinearLayout)card.getParent()).removeView(card);
        target.addView(card,first?0:target.getChildCount());
        if(focus!=null)focus.requestFocus();
    }

    private TextView titled(LinearLayout parent,String title,int size,int icon) {
        TextView label=heading(parent,title,size);
        label.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,0,0,0);
        label.setCompoundDrawablePadding(dp(10));
        return label;
    }

    private void buildHeader(){
        LinearLayout bar=new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        foreground.addView(bar,new LinearLayout.LayoutParams(-1,-2));
        bar.setMinimumHeight(dp(56));
        TextView name=heading(bar,"知更",largeType()?21:24);
        if(!largeType()){
            // Preserve the robin's own colors. The dark surface needs a light backing.
            name.setCompoundDrawableTintList(null);
            name.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    night?R.drawable.ic_robin_badge:R.drawable.ic_shengjing,0,0,0);
            name.setCompoundDrawablePadding(dp(10));
        }
        name.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        Button watchLink=button(bar,"手表",()->go(SetupActivity.class));
        watchLink.setContentDescription("手表核对与手机权限");
        watchLink.setTextColor(INK);
        watchLink.setBackground(Glass.control(this,Glass.ROW,22));
        watchLink.setPadding(dp(6),dp(5),dp(6),dp(5));
        watchLink.setMinWidth(dp(48));
        watchLink.setMinimumWidth(dp(48));
        if(!largeType()){
            Drawable glyph=getDrawable(R.drawable.ic_watch).mutate();
            glyph.setTint(INK);
            watchLink.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(INK));
            watchLink.setCompoundDrawablesRelativeWithIntrinsicBounds(glyph,null,null,null);
            watchLink.setCompoundDrawablePadding(dp(5));
        }
        type(watchLink,17,48);
        LinearLayout.LayoutParams watchSize=new LinearLayout.LayoutParams(-2,-2);
        watchSize.setMarginEnd(dp(2));
        watchLink.setLayoutParams(watchSize);
        settings=new ImageButton(this);
        settings.setContentDescription("场景与提醒设置");
        settings.setImageResource(R.drawable.ic_tune);
        settings.setImageTintList(android.content.res.ColorStateList.valueOf(INK));
        settings.setBackground(Glass.control(this,Glass.ROW,24));
        settings.setOnClickListener(v->go(OptionsActivity.class));
        bar.addView(settings,new LinearLayout.LayoutParams(dp(48),dp(48)));
    }

    private void buildMonitor(){
        hero=stack(foreground);
        lens=new SoundLens(this);
        status=heading(hero,"",27);
        status.setPadding(0,0,0,0);
        status.setIncludeFontPadding(false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        pauseSlot=stack(hero);
        mode=text(hero,"",night?18:16);
        mode.setPadding(0,dp(4),0,0);
        mode.setIncludeFontPadding(false);
        signal=stack(hero);
        listen=button(hero,"开始监听",this::pressListen);
        primary(listen);
        type(listen,21,night?56:52);
        listen.setPadding(dp(16),dp(7),dp(18),dp(7));
        listen.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(onAccent()));
        listen.setCompoundDrawablePadding(dp(6));
        listen.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->centerIcon(listen));
        monitor=stack(layout);
        monitor.setPadding(0,0,0,dp(4));
        deliveryHint=text(monitor,"",16);
        deliveryHint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        accessStart=button(monitor,"大字、听障模式与家人协助",()->go(AccessActivity.class));
        pauseGroup=stack(pauseSlot);
        pauseControls=new LinearLayout(this);
        pauseControls.setGravity(Gravity.CENTER);
        pauseControls.setOrientation(LinearLayout.VERTICAL);
        pauseGroup.addView(pauseControls,new LinearLayout.LayoutParams(-1,-2));
        quiet=button(pauseControls,"暂停真实提醒",()->{
            if(shownPauseSession!=app.audioSession || shownPauseRevision!=app.pauseRevision ||
                    displayedQuiet!=app.policy.isQuiet() || (!app.listening && !displayedQuiet)){
                refresh();
                return;
            }
            app.setQuiet(!displayedQuiet);
            refreshAfterPause();
        });
        timed=button(pauseControls,"限时暂停",this::choosePause);
        pauseNotice=text(pauseGroup,"",16);
        pauseNotice.setGravity(Gravity.CENTER);
        recovery=button(monitor,"检查设备设置",()->go(SetupActivity.class));
        notificationsHelp=button(monitor,"开启手机通知",()->go(SetupActivity.class));
        chooseSounds=button(monitor,"选择要提醒的声音",()->go(OptionsActivity.class));
        for(Policy.Kind kind:Policy.Kind.values()){
            channelHelp.put(kind,button(monitor,"",()->{
                String id=Alerts.channel(kind,app.policy.getScene());
                fixChannel(TouchSignals.resolve(this,id));
            }));
        }
        ringHelp=button(monitor,"开启待确认铃声通知",()->fixChannel(Alerts.UNCERTAIN));
        interruptionHelp=button(monitor,"开启监听中断通知",()->fixChannel(Alerts.INTERRUPTED));
        statusHelp=button(monitor,"开启监听状态通知",()->fixChannel(Alerts.STATUS));
        placement=card();
        placementText=text(placement,"",18);
        placementText.setTextColor(WARNING);
        placementText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hidePlacement=button(placement,"收起这次建议",()->{
            app.conditions.hidePlacement();
            refresh();
        });
        checkInput=button(placement,"检查麦克风设置",()->go(SetupActivity.class));
        placement.setVisibility(View.GONE);
    }

    private void pressListen(){
        if(requestedListening!=null || SystemClock.uptimeMillis()<acceptNextTapAt)return;
        // A notification action or another screen may already have changed the session.
        if(wasListening==null || wasListening!=app.listening || shownSession!=app.audioSession){
            refresh();
            return;
        }
        toggleListening();
    }

    @Override void listeningRequested(boolean start){
        long now=SystemClock.uptimeMillis();
        requestedListening=start;
        requestDeadline=now+3000;
        acceptNextTapAt=now+420;
        updateListenButton();
    }

    private void updateListenButton(){
        if(requestedListening!=null){
            handler.removeCallbacks(checkRequest);
            if(requestedListening!=app.listening && SystemClock.uptimeMillis()<requestDeadline
                    && shownSession==app.audioSession){
                listen.setEnabled(false);
                show(listen,requestedListening?"正在启动":"正在停止");
                handler.postDelayed(checkRequest,120);
                return;
            }
            requestedListening=null;
        }
        // Do not turn an in-progress tap on Start into a tap on Stop.
        if(listen.isPressed() && wasListening!=null)return;
        shownSession=app.audioSession;
        listen.setEnabled(true);
        if(wasListening==null || wasListening!=app.listening){
            wasListening=app.listening;
            listen.setBackground(Glass.control(this,app.listening?Glass.STOP:Glass.PRIMARY,night?15:28));
            listen.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    app.listening?R.drawable.ic_front_stop:R.drawable.ic_front_play,0,0,0);
        }
        show(listen,app.listening?"停止监听":"开始监听");
    }

    private void fixChannel(String id){
        if(getSystemService(NotificationManager.class).getNotificationChannel(id)==null)systemSettings(true);
        else channelSettings(id);
    }

    // TextView centers its label but leaves a start drawable at the far edge.
    // Translate only the glyph through the unused space, preserving the full touch
    // target, the native button label and the intrinsic width for future wraps.
    private static void centerIcon(Button button){
        Drawable glyph=button.getCompoundDrawablesRelative()[0];
        var label=button.getLayout();
        if(glyph==null || label==null)return;
        int spare=button.getWidth()-button.getCompoundPaddingLeft()-button.getCompoundPaddingRight();
        int x=label.getLineCount()==1?Math.max(0,Math.round((spare-label.getLineWidth(0))*.5f)):0;
        if(button.getLayoutDirection()==View.LAYOUT_DIRECTION_RTL)x=-x;
        glyph.setBounds(x,0,x+glyph.getIntrinsicWidth(),glyph.getIntrinsicHeight());
    }

    // Use the full backdrop only when the headline and choices fit to the left of the sun.
    // Warnings, a waiting response and large type always take precedence over artwork.
    private void monitorLayout(ListeningHealth health) {
        place(pauseGroup,health.quiet?pauseSlot:app.home.count()==0?monitor:pauseFooter,false);
        var config=getResources().getConfiguration();
        boolean urgent=pendingReminder || promotedHouse || health.quiet || health.stalled
                || health.blank || app.sessionReport.state.needsAttention()
                || (app.listening && (!health.mic || health.noDelivery()));
        boolean expanded=elder || largeType();
        int kind;
        if(urgent || expanded || config.screenHeightDp<530)kind=PLAIN;
        else if(night || config.screenHeightDp<640 || config.screenWidthDp<345
                || app.companion.active() || status.length()>6)kind=WAVE;
        else kind=WINDOW;
        int titleSize=kind==PLAIN?(largeType()?24:27):night?35:
                config.fontScale>1.1f || config.screenWidthDp<370?29:32;
        // Leave the sun and its largest animated contour clear even at intermediate font sizes.
        int maxText=kind==WINDOW?dp((int)(Math.min(648,config.screenWidthDp)*.58f))-foreground.getPaddingLeft():Integer.MAX_VALUE;
        if(mode.getMaxWidth()!=maxText){
            mode.setMaxWidth(maxText);
            status.setMaxWidth(maxText);
            for(TextView label:new TextView[]{status,mode}){
                label.setLayoutParams(new LinearLayout.LayoutParams(kind==WINDOW?-2:-1,-2));
            }
        }
        if(kind==panelMode)return;
        panelMode=kind;
        boolean window=kind==WINDOW, wave=kind==WAVE;
        if(lens.getParent() instanceof android.view.ViewGroup old)old.removeView(lens);
        lens.compact(!window);
        if(window){
            panorama.addView(lens,0,new FrameLayout.LayoutParams(-1,-1));
        }else if(wave){
            int size=config.screenHeightDp<690?64:100;
            var area=new LinearLayout.LayoutParams(-1,dp(size));
            area.setMargins(0,dp(15),0,dp(4));
            signal.addView(lens,area);
        }else lens.rest();
        // Let the banner grow with font metrics rather than pinning labels to a fixed height.
        hero.setPadding(0,dp(kind==PLAIN?4:14),0,dp(window?100:6));
        foreground.setMinimumHeight(window?dp(310):0);
        type(status,titleSize);
        mode.setTextColor(window?INK:muted);
        var size=new LinearLayout.LayoutParams(window?-2:-1,-2);
        size.topMargin=dp(kind==PLAIN?7:12);
        listen.setLayoutParams(size);
    }

    private void familyLayout(boolean promote,boolean limited){
        var config=getResources().getConfiguration();
        boolean inline=!promote && !limited && !elder && !app.store.visual("readable")
                && config.screenWidthDp>=362 && config.fontScale<=1.1f;
        int style=promote?2:inline?1:0;
        if(titleStyle==style)return;
        titleStyle=style;
        int inset=dp(promote?13:5);
        house.setPadding(inset,dp(promote?10:7),inset,dp(promote?10:5));
        house.setBackground(promote?new Glass.Surface(this,Glass.ACCENT,20):null);
        houseTitle.setOrientation(inline?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        homeStatus.setLayoutParams(new LinearLayout.LayoutParams(inline?0:-1,-2,inline?1f:0f));
        houseButton.setLayoutParams(new LinearLayout.LayoutParams(inline?-2:-1,-2));
        houseButton.setPadding(dp(12),dp(7),dp(12),dp(7));
        if(inline){
            type(houseButton,night?17:16,48);
            houseButton.setTextColor(BLUE);
            houseButton.setBackground(Glass.control(this,night?Glass.ROW:Glass.CONTROL,24));
        }else{
            type(houseButton,18,56);
            primary(houseButton);
        }
        houseButton.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(inline?BLUE:onAccent()));
    }

    private static void settleEntry(View view){
        view.animate().cancel();
        view.setAlpha(1f);
        view.setTranslationY(0);
    }

    private void reveal(View view,int distance){
        settleEntry(view);
        if(!motionEnabled() || !view.isShown() || view.getWindowVisibility()!=View.VISIBLE)return;
        view.setAlpha(.78f);
        view.setTranslationY(dp(distance));
        view.animate().alpha(1f).translationY(0).setDuration(185)
                .setInterpolator(Glass.EASE).start();
    }

    private void toggleVisits(){
        if(!moreVisits.isShown())return;
        visitsExpanded=!visitsExpanded;
        openingVisits=visitsExpanded;
        refresh();
        if(visitsExpanded && moreVisits.isShown())reveal(visitOptions,-6);
    }

    // Reveal the opening choices only in response to a tap. Never move a user who is
    // reading further down the page when a timer ticks or a reminder changes.
    private void revealVisits(){
        if(!openingVisits || !visitsExpanded || !visitOptions.isShown())return;
        openingVisits=false;
        Rect frame=new Rect();
        moreVisits.getDrawingRect(frame);
        scroller.offsetDescendantRectToMyCoords(moreVisits,frame);
        int top=frame.top-scroller.getScrollY();
        Rect choices=new Rect();
        visitOptions.getDrawingRect(choices);
        scroller.offsetDescendantRectToMyCoords(visitOptions,choices);
        int bottom=choices.bottom+dp(8)-scroller.getHeight();
        if(top>=0 && bottom<=scroller.getScrollY())return;
        int y=Math.max(0,top<0?frame.top-dp(8):Math.min(frame.top-dp(8),bottom));
        if(motionEnabled())scroller.smoothScrollTo(0,y);
        else scroller.scrollTo(0,y);
    }

    private void showVisits(boolean active){
        // An existing wait must remain reachable even if the user changed display mode.
        boolean offer=!elder && !active && app.home.doorCount()==0;
        if(!offer)visitsExpanded=openingVisits=false;
        boolean reveal=!offer || visitsExpanded;
        moreVisits.setVisibility(offer?View.VISIBLE:View.GONE);
        show(moreVisits,visitsExpanded?"收起来访安排":"更多来访安排");
        visitChevron.setLevel(visitsExpanded?10_000:0);
        if(android.os.Build.VERSION.SDK_INT>=30){
            String state=visitsExpanded?"已展开":"已收起";
            if(!state.equals(moreVisits.getStateDescription()))moreVisits.setStateDescription(state);
        }
        if(reveal!=(visitOptions.getVisibility()==View.VISIBLE)){
            settleEntry(visitOptions);
            if(!reveal && visitOptions.hasFocus())moreVisits.requestFocus();
            visitOptions.setVisibility(reveal?View.VISIBLE:View.GONE);
        }
        place(arrival,active?activeVisit:visitOptions,false);
        arrival.setVisibility(offer || active?View.VISIBLE:View.GONE);
    }

    private void pauseLayout(){
        boolean inline=!largeType() && !elder && !app.store.visual("readable")
                && getResources().getConfiguration().screenWidthDp>=360;
        if(inline==(pauseControls.getOrientation()==LinearLayout.HORIZONTAL))return;
        pauseControls.setOrientation(inline?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        for(Button action:new Button[]{quiet,timed}){
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(inline?0:-1,-2,inline?1:0);
            int side=inline?dp(3):0;
            p.setMargins(side,dp(4),side,dp(4));
            action.setLayoutParams(p);
        }
    }
    private void choosePause(){
        long active=app.audioSession;
        new android.app.AlertDialog.Builder(this).setTitle("暂时不接收声音提醒")
            .setMessage("仍在收音，等候和任务按原时间到期。恢复后只提醒新的声音。辅助连接会断开。停止监听会结束任务和暂停计时。")
            .setPositiveButton("暂停 10 分钟",(d,i)->pause(active,10))
            .setNeutralButton("暂停 30 分钟",(d,i)->pause(active,30))
            .setNegativeButton("取消",null).show();
    }
    private void pause(long active,int minutes){
        if(app.audioSession!=active)return;
        app.pauseFor(minutes);
        refreshAfterPause();
    }

    // A user-initiated pause moves the resume control next to the headline. Bring it
    // into view once, never scroll in response to the background countdown.
    private void refreshAfterPause(){
        refresh();
        if(app.policy.isQuiet() && scroller.getScrollY()>0){
            if(motionEnabled())scroller.smoothScrollTo(0,0);
            else scroller.scrollTo(0,0);
        }
    }
    @Override void refresh(){
        app.checkPause(SystemClock.elapsedRealtime());
        pauseLayout();
        timed.setVisibility(app.listening && !app.policy.isQuiet()?View.VISIBLE:View.GONE);
        shortcuts.setVisibility(elder?View.GONE:View.VISIBLE);
        updateListenButton();
        if(!quiet.isPressed()){
            displayedQuiet=app.policy.isQuiet();
            shownPauseRevision=app.pauseRevision;
            shownPauseSession=app.audioSession;
            quiet.setVisibility(app.listening || displayedQuiet?View.VISIBLE:View.GONE);
            show(quiet,displayedQuiet?"恢复真实提醒":"暂停真实提醒");
        }
        recovery.setVisibility(app.sessionReport.state.needsAttention()?View.VISIBLE:View.GONE);
        ListeningHealth health=new ListeningHealth(app);
        boolean notify=health.notify,mic=health.mic;
        accessStart.setVisibility(!app.listening && (!mic || !notify) && !elder && !hearing?View.VISIBLE:View.GONE);
        int target=dp(elder || largeType()?60:48);
        if(settings.getLayoutParams().width!=target)
            settings.setLayoutParams(new LinearLayout.LayoutParams(target,target));
        chooseSounds.setVisibility(health.enabled.isEmpty()?View.VISIBLE:View.GONE);
        ringHelp.setVisibility(health.ringBlocked?View.VISIBLE:View.GONE);
        interruptionHelp.setVisibility(health.stopBlocked?View.VISIBLE:View.GONE);
        statusHelp.setVisibility(health.statusBlocked?View.VISIBLE:View.GONE);
        notificationsHelp.setVisibility(!notify && mic?View.VISIBLE:View.GONE);
        StringJoiner names=new StringJoiner("、");
        StringJoiner visitorSounds=new StringJoiner("、");
        for(Policy.Kind kind:Policy.Kind.values()){
            Button fix=channelHelp.get(kind);
            if(!health.enabled.contains(kind)){
                fix.setVisibility(View.GONE);
                continue;
            }
            names.add(kind.title);
            if(!notify){
                fix.setVisibility(View.GONE);
                continue;
            }
            boolean open=health.available(kind);
            if(open && kind!=Policy.Kind.ALARM)visitorSounds.add(kind.title);
            if(!health.tactile.contains(kind)){
                show(fix,kind.title+(open?"振动可能受限，去设置":"通知已关闭，去设置"));
                fix.setVisibility(View.VISIBLE);
            }else fix.setVisibility(View.GONE);
        }
        String delivery=health.detail;
        if(!app.listening && !health.quiet && (!mic || !notify))
            delivery=mic?"需开启手机通知":notify?"需允许使用麦克风":"需开启麦克风和通知";
        String link=app.companion.active()?"\n"+app.companion.status():"";
        boolean warning=app.listening && !health.headline.isEmpty();
        boolean advisory=warning && mic && !health.noDelivery() && !health.stalled && !health.blank;
        boolean running=app.listening && mic && app.sessionReport.windows>0 && !health.stalled && !health.blank;
        CharSequence before=status.getText();
        String idle="尚未开始监听".equals(app.status)?"尚未监听":app.status;
        show(status,warning && !advisory?health.headline:running?"正在监听":app.listening?"准备监听中":idle);
        if(before.length()>0 && !android.text.TextUtils.equals(before,status.getText()))reveal(status,4);
        int color=warning && !advisory?WARNING:INK;
        if(status.getCurrentTextColor()!=color)status.setTextColor(color);
        lens.state(running,health.quiet);
        if(advisory)delivery=health.headline+"\n"+health.detail;
        if(advisory!=(deliveryHint.getBackground()!=null)){
            deliveryHint.setBackground(advisory?new Glass.Surface(this,Glass.SHEET,14):null);
            int side=advisory?dp(13):0,vertical=advisory?dp(10):dp(5);
            deliveryHint.setPadding(side,vertical,side,vertical);
            var p=new LinearLayout.LayoutParams(-1,-2);
            p.topMargin=advisory?dp(10):0;
            p.bottomMargin=advisory?dp(6):0;
            deliveryHint.setLayoutParams(p);
        }
        show(deliveryHint,delivery);
        deliveryHint.setVisibility(delivery.isEmpty()?View.GONE:View.VISIBLE);
        if(deliveryHint.getCurrentTextColor()!=(warning?WARNING:muted))
            deliveryHint.setTextColor(warning?WARNING:muted);
        if(!houseButton.isPressed() && !taskRows.pressed())
            updateWait(visitorSounds.toString(),mic && notify,health.stalled || health.blank);
        boolean linked=app.companion.active();
        boolean busy=app.home.count()>0 || app.events.isWaiting(SystemClock.elapsedRealtime());
        int gap=app.listening && !health.quiet && app.home.count()==0 && delivery.isEmpty()?dp(10):0;
        if(pauseGroup.getPaddingTop()!=gap)pauseGroup.setPadding(0,gap,0,0);
        pauseNotice.setVisibility(app.listening && !health.quiet?View.VISIBLE:View.GONE);
        show(pauseNotice,(busy?"暂停仍收音并计时，停止监听会结束任务。":"暂停提醒时仍在收音。")+
                (linked?"暂停会断开辅助连接。":""));
        updatePlacement((health.blank || (running && !health.enabled.isEmpty())) && !health.quiet && mic);
        // This is historical manual feedback only. Read the channel fingerprints again
        // after return from settings or every 15 s, independently of live delivery checks.
        long now=SystemClock.elapsedRealtime();
        if(now>=nextWatchRead){
            lastWatchSummary=WatchCheck.summary(app);
            nextWatchRead=now+15_000;
        }
        show(watch,(mic && notify?"手机权限已开启":"手机权限待设置")+"\n"+lastWatchSummary);
        show(setup,mic && notify?"检查权限与手表":"设置权限与手表");
        // Keep a finger-down confirmation tied to the item the person actually saw.
        if(!acknowledge.isPressed() && !detail.isPressed() && !pendingList.isPressed()
                && !listen.isPressed() && !quiet.isPressed() && !timed.isPressed()
                && !history.isPressed() && !houseButton.isPressed() && !taskRows.pressed()){
            long previous=displayedId;
            if(displayedRevision!=app.historyRevision || wallTime.getAsLong()>=refreshRecentAt) updateRecent();
            arrangeCards();
            monitorLayout(health);
            if(pendingReminder && previous!=displayedId)reveal(recent,-7);
        }
        String scene=app.policy.getScene().title;
        String sounds=health.enabled.isEmpty()?"未选择关注声音":names.toString();
        String single=scene+" · "+sounds;
        boolean split=largeType() || (panelMode==WINDOW &&
                mode.getPaint().measureText(single)>mode.getMaxWidth()-dp(3));
        show(mode,(split?scene+"\n"+sounds:single)+link);
    }

    private void updatePlacement(boolean active){
        Hint hint=active?(app.blankInput?Hint.NO_SIGNAL:app.conditions.current(SystemClock.elapsedRealtime())):Hint.NONE;
        placement.setVisibility(hint==Hint.NONE?View.GONE:View.VISIBLE);
        if(hint==Hint.NONE)return;
        boolean zero=hint==Hint.NO_SIGNAL;
        hidePlacement.setVisibility(zero?View.GONE:View.VISIBLE);
        checkInput.setVisibility(zero?View.VISIBLE:View.GONE);
        boolean door=app.policy.isEnabled(Policy.Kind.KNOCK) || app.policy.isEnabled(Policy.Kind.DOORBELL);
        boolean clock=app.policy.isEnabled(Policy.Kind.ALARM);
        String target="想听的声源";
        if(door && (!clock || app.events.isWaiting(SystemClock.elapsedRealtime())))target="门口";
        else if(clock && (!door || app.home.count()>0))target="闹钟";
        show(placementText,zero?"有声音输入后会自动恢复，正在等候的任务仍按原时间到期。":
                "周围声音持续较响，轻声可能被盖住。试着把手机放近"+target+"，远离背景声。");
    }

    private void updateWait(String sounds,boolean permissions,boolean stalled){
        long remaining=app.waitRemainingMs();
        boolean active=remaining>0;
        long now=SystemClock.elapsedRealtime();
        var tip=app.tip(now);
        HomeAgent.Guidance guide=app.home.guidance();
        int count=app.home.count();
        String summary=count==0?"想留意什么？":guide.summary;
        String problem=app.activeIssue();
        boolean suggest=guide.step==HomeAgent.Step.WAIT && count>0 && permissions && !stalled
                && app.listening && problem.isEmpty();
        var next=suggest?app.home.nextStep():null;
        boolean handoff=next!=null && !next.extendsTime() && HomeNextStepCard.canOffer(app,next);
        String label=count>0 ? "查看家庭任务" : "一句话安排";
        if (guide.step==HomeAgent.Step.REVIEW) label="核对家庭任务";
        else if (guide.step==HomeAgent.Step.BLOCKED) label="查看受阻的任务";
        else if (guide.step==HomeAgent.Step.EXTEND) label="查看到期安排";
        else if (guide.step==HomeAgent.Step.RECHECK_SOUND) label="查看声音建议";
        else if (handoff) {
            summary=HomeNextStepCard.question(next);
            label="查看本轮建议";
        } else if (tip!=null) {
            summary=(app.home.count()>0 ? summary+"\n" : "")+tip.title;
            label="查看家庭建议";
        }
        boolean promote=guide.step!=HomeAgent.Step.WAIT || tip!=null || handoff;
        if (!promote && suggest) {
            var usual=app.usual(now);
            if (usual!=null) {
                summary=summary+"\n"+usual.title;
                label="核对常用组合";
                promote=true;
            }
        }
        // Only a decision about a real event should move the monitor. Suggestions stay below.
        promotedHouse=guide.step==HomeAgent.Step.REVIEW;
        boolean paused=app.policy.isQuiet() && count>0 && !promote;
        familyLayout(promote,!paused && !problem.isEmpty());
        show(homeStatus,paused?"任务计时中":!problem.isEmpty()?problem:titleStyle==1 && count>0?"正在留意":summary);
        show(houseButton,label);
        composeHome=count==0 && !promote;
        taskRows.update(app.home,now);
        if (waitAction.isPressed()) return;
        boolean planned=app.assistant.active();
        boolean quick=app.home.doorCount()==0 && (active || planned);
        showVisits(quick);
        if (app.home.doorCount()>0) return;
        displayedWaitId=app.events.waitId();
        if(active!=showingWait)
            arrival.setBackground(new Glass.Surface(this,active?Glass.ACCENT:Glass.SHEET,26));
        showingWait=active;
        String reason="";
        if(!app.listening)reason="请先开始监听，再开启来访等候。";
        else if(!permissions)reason="请在设备设置中允许麦克风和通知。";
        else if(app.policy.isQuiet())reason="提醒已暂停，恢复后才能收到来访提醒。";
        else if(stalled)reason=app.blankInput?"收不到声音，请检查麦克风。":"请先恢复声音处理。";
        else if(sounds.isEmpty())reason="请先开启敲门或门铃提醒和对应的系统通知。";
        show(assistant,planned ? (app.assistant.phase()==org.shengjing.core.VisitAgent.Phase.BLOCKED ? "检查来访通知" :
                app.assistant.linkedId()>0 ? "查看来访并确认" : "查看等候进展") : "来访助手 · 帮我安排");
        show(waitTitle,active?"等候中 · 剩余 "+((remaining+59999)/60000)+" 分钟":"等人来访");
        show(waitHint,reason.isEmpty()?"关注"+sounds+"。若你未确认，又听到来访声，最多补提醒一次。":reason);
        if (planned) {
            show(waitTitle,org.shengjing.core.VisitAgent.title(app.assistant.plan().goal) + " · 剩余 "
                    + ((remaining+59999)/60000) + " 分钟");
            if (reason.isEmpty()) show(waitHint,app.assistant.latest());
        }
        waitHint.setTextColor(active && !reason.isEmpty()?WARNING:muted);
        show(waitAction,active?"结束等候":"等候 30 分钟");
        waitAction.setEnabled(active || reason.isEmpty());
        if(wasEnabled==null || wasEnabled!=waitAction.isEnabled()){
            wasEnabled=waitAction.isEnabled();
            waitAction.setBackground(Glass.control(this,wasEnabled?Glass.CONTROL:Glass.DISABLED,23));
        }
    }

    private void toggleWait(){
        // A tap on “end” during the final second must not start a new half hour.
        if (arrival.isShown() && app.home.doorCount()==0 && displayedWaitId==app.events.waitId()) {
            if(showingWait)app.endWait();
            else if(waitAction.isEnabled())app.beginWait();
        }
        refresh();
    }

    private void updateRecent(){
        displayedRevision=app.historyRevision;
        // A test or an ACK of a different sound must not hide an unanswered real
        // reminder. Only bring back recent items. Older ones stay in the filtered list.
        long now=wallTime.getAsLong();
        EventHistory.Entry e=app.history.find(app.latestId);
        EventHistory.Entry next=null;
        int unanswered=0;
        for(EventHistory.Entry entry:app.history.snapshot()){
            if(entry.simulated || entry.feedback!=EventHistory.Feedback.PENDING)continue;
            unanswered++;
            if(entry.time<=now && now-entry.time<=5*60_000L)next=entry;
        }
        if(next!=null)e=next;
        refreshRecentAt=next==null?Long.MAX_VALUE:next.time+5*60_000L+1;
        displayedId=e==null?-1:e.id;
        recent.setVisibility(e==null && unanswered==0?View.GONE:View.VISIBLE);
        detail.setVisibility(e==null?View.GONE:View.VISIBLE);
        boolean pending=next!=null;
        pendingReminder=pending;
        pendingList.setVisibility(unanswered>(pending?1:0)?View.VISIBLE:View.GONE);
        show(pendingList,"待反馈的真实提醒（"+unanswered+" 条）");
        recentTitle.setVisibility(pending?View.GONE:View.VISIBLE);
        latest.setCompoundDrawablesRelativeWithIntrinsicBounds(0,0,0,0);
        if(e!=null){
            int symbol=e.kind==Policy.Kind.KNOCK?R.drawable.ic_door:
                    e.kind==Policy.Kind.ALARM && !e.uncertainRing?R.drawable.ic_helper_clock:R.drawable.ic_bell;
            AssistantUi.labelled(this,latest,symbol);
        }
        if(android.os.Build.VERSION.SDK_INT>=28)latest.setAccessibilityHeading(pending);
        acknowledge.setVisibility(pending?View.VISIBLE:View.GONE);
        recent.setBackground(new Glass.Surface(this,pending?Glass.ACCENT:Glass.SHEET,20));
        type(latest,e==null?17:pending?(hearing && !largeType()?34:27):22);
        latest.setAccessibilityLiveRegion(hearing && pending?
                View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE:View.ACCESSIBILITY_LIVE_REGION_POLITE);
        latest.setTextColor(e==null?muted:e.uncertainRing?WARNING:INK);
        latest.setTypeface(Typeface.DEFAULT,pending?Typeface.BOLD:Typeface.NORMAL);
        show(latest,hearing && pending && !e.uncertainRing ? "请留意 · "+e.title() : e==null?"还没有提醒记录":(e.simulated?"测试提醒 · ":"")+e.title());
        latestMeta.setVisibility(e==null?View.GONE:View.VISIBLE);
        String when=e==null?"":pending?recentTime(e.time,now):date(e.time);
        show(latestMeta,e==null?"":when+(pending && largeType()?"\n":" · ")+HistoryActivity.deliveryText(e.delivery)+
                (pending?"":" · "+HistoryActivity.feedbackText(e.feedback))+
                (e.review==EventHistory.RingReview.NONE?"":"\n本人核对 · "+e.review.title));
        int count=0;
        for(Policy.Scene scene:Policy.Scene.values())for(Policy.Kind kind:Policy.Kind.values())
            if(kind!=Policy.Kind.ALARM && !app.policy.isLessFrequent(scene,kind) && app.frequentReports(scene,kind)>=App.REPORTS_NEEDED)count++;
        show(history,count==0?"查看提醒记录与反馈":"查看提醒记录与反馈（"+count+" 条建议）");
    }
    private String recentTime(long stamp,long now){
        // Use the same clock as the five-minute cutoff, including on a midnight rollover.
        ZoneId zone=ZoneId.systemDefault();
        var heard=Instant.ofEpochMilli(stamp).atZone(zone);
        var today=Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        long midnight=today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        refreshRecentAt=Math.min(refreshRecentAt,midnight);
        return (heard.toLocalDate().equals(today)?"今天 ":"昨天 ")+HOUR.format(heard);
    }
    static String date(long time){return DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(new Date(time));}
}
