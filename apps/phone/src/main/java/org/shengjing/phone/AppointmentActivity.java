package org.shengjing.phone;

import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.InputFilter;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;
import org.shengjing.core.AppointmentText;
import org.shengjing.core.AppointmentText.Draft;
import org.shengjing.core.AppointmentText.Kind;
import org.shengjing.core.HomeAgent;
import org.shengjing.core.HomeRequest;
import org.shengjing.core.VisitIntent;
import org.shengjing.phone.AppointmentBook.Entry;
import org.shengjing.phone.AppointmentBook.State;

/** Review-only UI until an explicit button is pressed. Nothing from this page reaches the cloud. */
public final class AppointmentActivity extends PhoneScreen {
    static final String REVIEW="org.shengjing.phone.REVIEW_TIME";
    private static final DateTimeFormatter FORMAT=DateTimeFormatter.ofPattern("uuuu年M月d日 HH:mm");
    private static final String HELP="未能确定一项来访时间。请只提供一个日期和时间，或手动选择。";
    private LinearLayout body;
    private AppointmentBook book;
    private int generation;
    private EditText input;
    private boolean listing;
    private long nextRefresh;
    private ZoneId zone;
    private String snapshot="";
    private TextView note;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        book=new AppointmentBook(this);
        // A shared, unambiguous appointment can reach propose() before the first page().
        zone=ZoneId.systemDefault();
        body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        layout.addView(body);
        Intent intent=getIntent();
        setIntent(new Intent());
        if(state!=null || (intent.getFlags()&Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)!=0){
            list("请核对已保存的预约。未保存的草稿已丢弃。");
        }else if(REVIEW.equals(intent.getAction())){
            Draft draft=decode(intent);
            if(draft==null)list(HELP);
            else route(draft);
        }else list("");
    }
    private static Draft decode(Intent intent){
        try{
            String kind=intent.getStringExtra("kind");
            String date=intent.getStringExtra("date"),clock=intent.getStringExtra("clock");
            if(kind==null || date==null || clock==null)return null;
            int delta=intent.getIntExtra("shift",0);
            if(clock.isEmpty()!=(delta!=0) || delta< -180 || delta>180)return null;
            return new Draft(kind.isEmpty()?null:Kind.valueOf(kind),date.isEmpty()?null:LocalDate.parse(date),
                    clock.isEmpty()?null:LocalTime.parse(clock),delta,intent.getBooleanExtra("change",false));
        }catch(RuntimeException invalid){return null;}
    }

    private String time(long millis){return FORMAT.format(Instant.ofEpochMilli(millis).atZone(zone));}
    private void page(String title){
        generation++;
        listing=false;
        zone=ZoneId.systemDefault();
        if(input!=null){input.setText("");input=null;}
        body.removeAllViews();
        revealContent(body);
        scroller.scrollTo(0,0);
        heading(body,title,28);
        if(android.os.Build.VERSION.SDK_INT>=28)body.setAccessibilityPaneTitle(title);
        note=text(body,"",18);
        note.setTextColor(WARNING);
        note.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        note.setVisibility(View.GONE);
    }
    private void message(String value){
        show(note,value);
        note.setVisibility(value.isEmpty()?View.GONE:View.VISIBLE);
    }
    private Button action(LinearLayout panel,String label,Runnable run){
        int source=generation;
        Button b=button(panel,label,()->{
            if(source!=generation || isDestroyed() || isFinishing())return;
            if(!zone.equals(ZoneId.systemDefault())){list("时区已改变，请按本机当前时间重新核对。");return;}
            run.run();
        });
        b.setFilterTouchesWhenObscured(true);
        return b;
    }
    private void cancel(){action(body,"放弃草稿，回到预约",()->list(""));}
    private void notifyHelp(LinearLayout parent){
        if(!AppointmentReceiver.enabled(this)){
            text(parent,"预约通知没有开启。保存后可能无法提醒，请在手机上打开通知。",18).setTextColor(WARNING);
            action(parent,"检查通知设置",()->{
                if(notifications())channelSettings(AppointmentReceiver.CHANNEL);
                else systemSettings(true);
            });
        }
    }
    private void list(String info){
        page("来访预约");
        AppointmentReceiver.restore(this);
        listing=true;
        nextRefresh=Long.MAX_VALUE;
        message(info);
        List<Entry> rows=book.read();
        snapshot=stamp(rows);
        long now=System.currentTimeMillis();
        if(AppointmentReceiver.scheduleFailed()){
            text(body,"预约仍在本机，但未能安排系统提醒。请另行记下时间。",18).setTextColor(WARNING);
            action(body,"重试系统提醒",()->list(""));
        }
        if(!rows.isEmpty())notifyHelp(body);
        if(rows.isEmpty()){
            LinearLayout box=card(body);
            heading(box,"有人要来？",22);
            text(box,"在其他应用中选一条预约文字，通过系统分享给「知更 · 来访预约」。也可以直接在这里输入。",18);
            primary(action(box,"试一条预约",this::example));
        }
        for(Entry entry:rows){
            LinearLayout box=card(body);
            boolean due=entry.due(now);
            if(due)box.setBackground(new Glass.Surface(this,Glass.ACCENT,26));
            heading(box,entry.kind().title+(due?" · 时间到了":""),22);
            text(box,time(entry.at()),20);
            nextRefresh=Math.min(nextRefresh,due?entry.end():entry.at());
            if(due){
                String status=entry.state()==State.REQUESTED?"已请求预约通知。":"未能确认预约通知。";
                text(box,status+"请确认是否还需要留意这次来访。",17);
                primary(action(box,"准备等候",()->prepare(entry)));
            }else if(entry.state()!=State.PENDING)text(box,"系统时间已改变。此条已处理，不会重复发送。",17);
            action(box,"推迟半小时",()->review(entry.kind(),entry,entry.at()+1_800_000,"手动推迟 30 分钟"));
            action(box,"另选时间",()->pick(entry.kind(),entry,entry.at()));
            action(box,"删除预约",()->remove(entry));
        }
        if(!rows.isEmpty())action(body,"试一条预约",this::example);
        action(body,"输入预约或改期消息",this::compose);
        action(body,"手动新建预约",()->chooseKind(null));
        text(body,"使用本机时区 "+zone.getId()+"。系统可能延迟提醒。预约到时 30 分钟后失效，本机在下次检查时清理。",16);
        text(body,"只保存类别、时间和提醒状态。不会读取其他消息、保存原文、上传信息或自动打开麦克风。",16);
    }
    private String stamp(List<Entry> rows){
        return rows.toString()+AppointmentReceiver.enabled(this)+AppointmentReceiver.scheduleFailed();
    }
    @Override void refresh(){
        if(zone==null)return;
        if(!zone.equals(ZoneId.systemDefault())){list("时区已改变，请重新核对当地时间。");return;}
        if(listing && System.currentTimeMillis()>=nextRefresh)list("");
    }
    @Override protected void onResume(){
        super.onResume();
        if(listing && !snapshot.equals(stamp(book.read())))list("");
    }
    @Override protected void onPause(){
        if(input!=null)input.setText("");
        super.onPause();
    }
    private void remove(Entry entry){
        page("删除这次预约？");
        text(body,entry.kind().title+" · "+time(entry.at()),20);
        text(body,"只删除这项预约和它的到时提醒。已开始的家庭任务继续。",18);
        action(body,"确认删除预约",()->list(book.remove(entry)?"已删除预约。":"预约已变化，请重新查看。"));
        action(body,"保留预约",()->list(""));
    }
    private void compose(){
        page("输入预约或改期消息");
        LinearLayout box=card(body);
        text(box,"例如“维修师傅明天下午三点半上门”或“路上堵车，推迟半小时”。请省略姓名、地址和电话。",18);
        input=new EditText(this);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setHint("时间和来访事项");
        input.setHintTextColor(muted);
        input.setTextColor(INK);
        input.setMinLines(2);
        input.setMaxLines(6);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(AppointmentText.LIMIT+1)});
        fieldStyle(input);
        type(input,19,60);
        box.addView(input);
        primary(action(box,"在本机提取",()->{
            Draft draft=AppointmentText.parse(input.getText().toString(),LocalDate.now());
            if(draft==null)message(HELP);else route(draft);
        }));
        text(box,"只在本机处理。离开输入框所在页面或切到后台时清除文字。",16);
        action(body,"改用手动选择",()->chooseKind(null));
        cancel();
    }
    private void example(){
        Draft draft=AppointmentText.parse("维修师傅明天下午三点半上门",LocalDate.now());
        review(Kind.REPAIR,null,draft.target(System.currentTimeMillis(),0,zone),
                "本机示例“维修师傅明天下午三点半上门”。识别为上门服务，明天 15:30。");
    }
    private void chooseKind(Draft draft){
        page("选来访类别");
        text(body,draft==null?"先选类别，再选本地日期和时间。":"识别到时间，请你补充来访类别。",18);
        for(Kind kind:Kind.values())action(body,kind.title,()->{
            if(draft==null)pick(kind,null,System.currentTimeMillis()+3_600_000);
            else route(new Draft(kind,draft.day(),draft.time(),0,false));
        });
        cancel();
    }
    private void route(Draft draft){
        if(!draft.change() && draft.kind()==null){chooseKind(draft);return;}
        List<Entry> targets=book.read();
        targets.removeIf(e->(draft.kind()!=null && e.kind()!=draft.kind()) || e.end()<=System.currentTimeMillis());
        if(targets.isEmpty()){
            if(draft.change())list("未找到可改期的预约。没有更改现有安排，可手动新建。");
            else propose(draft,null);
            return;
        }
        page("核对是哪次预约");
        if(draft.delta()!=0)text(body,"本机提取到"+shift(draft.delta())+"。请选择原预约。",19);
        else text(body,"请选择要改时间的一项。其余预约保持原样。",18);
        for(Entry old:targets)action(body,old.kind().title+" · "+time(old.at()),()->propose(draft,old));
        if(!draft.change())action(body,"单独新建一项",()->propose(draft,null));
        cancel();
    }
    private static String shift(int delta){
        return (delta>0?"推迟":"提前")+Math.abs(delta)+" 分钟";
    }
    private void propose(Draft draft,Entry old){
        String why=draft.delta()!=0?"本机从消息中提取了"+shift(draft.delta())+"，以选中的预约时间为准。":
                "本机提取到 "+draft.time()+"。"+(draft.day()!=null?"按消息中的日期。":
                        old==null?"未写日期，按今天。":"未写日期，沿用原预约日期。");
        review(old==null?draft.kind():old.kind(),old,draft.target(System.currentTimeMillis(),old==null?0:old.at(),zone),why);
    }
    private void pick(Kind kind,Entry old,long at){
        int source=generation;
        var local=Instant.ofEpochMilli(at).atZone(zone);
        new DatePickerDialog(this,(v,y,m,d)->{
            if(source!=generation)return;
            new TimePickerDialog(this,(clock,h,minute)->{
                if(source!=generation)return;
                long next=AppointmentText.resolve(LocalDate.of(y,m+1,d),LocalTime.of(h,minute),zone);
                review(kind,old,next,"使用你手动选择的日期和时间。");
            },local.getHour(),local.getMinute(),true).show();
        },local.getYear(),local.getMonthValue()-1,local.getDayOfMonth()).show();
    }

    private void review(Kind kind,Entry old,long at,String why){
        page(old==null?"核对来访预约":"只改这次预约");
        List<Entry> reviewed=book.read();
        if(old!=null && !reviewed.contains(old)){list("原预约已变化，请重新选择。");return;}
        LinearLayout box=card(body);
        box.setBackground(new Glass.Surface(this,Glass.ACCENT,26));
        heading(box,kind.title,23);
        if(old!=null)text(box,"原时间　"+time(old.at()),18);
        if(at>0)heading(box,(old==null?"":"改为　")+time(at),22);
        text(box,why,18);
        text(box,"本机时区 "+zone.getId()+"。请核对日期，旧消息里的“明天”可能已经过期。",16);
        String fail="";
        if(!AppointmentText.future(System.currentTimeMillis(),at))
            fail="时间已过、当地时刻不唯一或超出范围，请选未来 31 天内的时间。";
        else if(AppointmentBook.duplicate(reviewed,kind,at))fail="同一类别和时间已有预约，不会重复保存。";
        else if(old==null && reviewed.size()>=AppointmentBook.LIMIT)fail="最多保存 8 项。请先删除不再需要的预约。";
        if(!fail.isEmpty())message(fail);
        else{
            for(Entry e:reviewed)if(e.at()==at)
                text(box,"同一时间还有"+e.kind().title+"，保留两项，合并一次到时提醒。",17).setTextColor(WARNING);
            text(box,"到时只发预约提示。监听需手动开启，已开始的任务不受影响。系统省电可能延迟通知。",17);
            notifyHelp(box);
            primary(action(box,old==null?"确认保存预约":"确认只改这一项",()->{
                boolean saved=book.save(reviewed,old,kind,at,zone,System.currentTimeMillis());
                list(saved?(AppointmentReceiver.enabled(this)?"预约已保存。":"预约已保存，但系统通知未开启。"):
                        "预约或时间已变化，未能保存，请核对。");
            }));
        }
        action(body,"重新选择日期和时间",()->pick(kind,old,at>0?at:System.currentTimeMillis()+3_600_000));
        cancel();
    }

    private boolean current(Entry e){
        return e.due(System.currentTimeMillis()) && book.read().contains(e);
    }
    private void prepare(Entry entry){
        if(!current(entry)){list("这次预约已变化或过期。");return;}
        page("准备等候");
        LinearLayout box=card(body);
        heading(box,entry.kind().title,22);
        text(box,"预约时间 "+time(entry.at())+"。知更只能留意敲门和门铃，不能判断来人身份。",18);
        if(!app.listening){
            text(box,"尚未开始监听。开启后会在本机收音，另行确认后才开始等候。停止请回首页。",18);
            primary(action(box,"手动开启监听",()->{
                if(!current(entry)){list("预约已失效。");return;}
                if(!app.listening)toggleListening();
                if(!isFinishing())message("请在允许权限并开始监听后，点下方核对等候。");
            }));
        }
        action(box,"核对等候任务",()->plan(entry));
        if(app.policy.isQuiet())action(box,"检查暂停设置",()->go(OptionsActivity.class));
        action(box,"查看家庭助手",()->go(HomeActivity.class));
        action(body,"返回预约列表",()->list(""));
    }
    private void plan(Entry entry){
        if(!current(entry)){list("预约已失效。");return;}
        app.tickAgents(SystemClock.elapsedRealtime());
        HomeRequest.Item item=new HomeRequest.Item(entry.kind().goal,30,true,VisitIntent.Mode.AUTO);
        HomeAgent.Plan plan=app.home.draft(Collections.singletonList(item));
        if(plan==null){message("已有同类任务或任务已满，请先查看家庭助手。");return;}
        String issue=app.homeIssue(plan);
        if(!issue.isEmpty()){message(issue);return;}
        page("核对等候任务");
        LinearLayout box=card(body);
        heading(box,HomeAgent.title(item.goal)+" · 30 分钟",22);
        text(box,"从现在开始，"+HomeAgent.policy(plan.shared)+"。确认后移除这条预约，其他预约保留。",18);
        primary(action(box,"确认开始等候",()->{
            if(!current(entry)){list("预约已失效。");return;}
            if(!app.startHome(plan,false)){message("监听或任务状态已变化，请重新核对。");return;}
            book.remove(entry);
            go(HomeActivity.class);
            finish();
        }));
        action(body,"暂不开始，返回预约",()->list(""));
    }
}
