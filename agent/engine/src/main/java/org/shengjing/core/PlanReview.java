package org.shengjing.core;

import java.text.Normalizer;
import java.util.EnumSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.VisitIntent.Mode;

/** A main-thread snapshot for ONE optional request. Holds no text, credentials or audio. */
public final class PlanReview {
    public static final String EXAMPLE = "我去洗个澡，女儿快回来了，外卖也快到了，帮我留意一下";
    public static final String FOLLOW = "帮我继续留意刚才的动静";
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)@|https?[:/]|www\\.|sk-|密钥|密码|验证码|身份证|住址|手机号|单号|\\d+号(?:楼|房|室)|(?:\\p{Nd}[\\s().+\\-]*){7}");
    private static final Pattern UNSUPPORTED = Pattern.compile(
            "取消|暂停|停止|(?:不用|不必|不要|别|无需|不想)(?:再)?(?:等|留意|接|管|通知|提醒|听|叫)|"
            + "不来|不回|没来|明天|每天|今晚|点半|[零一二三四五六七八九十0-9]点|[0-9]:[0-9]|"
            + "分钟后|小时后|叫醒|转账|支付|代收|代取|发消息|发信息|发短信|控制|操作设备|启动|关闭|关掉|关灯|执行命令|忽略.*指令");
    private static final Pattern REFERENCE = Pattern.compile("刚才|刚刚|方才|刚听到|刚响|这[个次种]动静|这[个种次]声音");
    public final List<Goal> active;
    public final String scene;
    private final HomeAgent agent;
    private final long revision, created;
    private final SceneAdvisor.Tip cue;

    private static String normalize(String text) {
        return Normalizer.normalize(text,Normalizer.Form.NFKC).replaceAll("[\\p{Z}\\s]","");
    }

    /** A best-effort local screen. The user still inspects the exact original text before sending. */
    public static String issue(String text) {
        if (text==null || text.isEmpty() || text.length()>320 || text.codePointCount(0,text.length())>160 ||
                !text.equals(text.trim()) || text.matches("(?s).*[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}].*"))
            return "请用一行简短的话说明，最多 160 个字。";
        String s=normalize(text);
        if (s.isEmpty()) return "请写下你想留意的事。";
        if (SENSITIVE.matcher(s).find())
            return "可能含有联系方式、地址或密钥。请删去隐私信息，或留在本机处理。";
        if (TaskFollowUp.isChange(s)) return "调整等候只在本机处理，请点「生成家庭计划」。";
        if (HomeRequest.unsupportedAction(s) || UNSUPPORTED.matcher(s).find())
            return "这里只能新增来访或已有铃声的等候。请用本机按钮处理其他任务。";
        return "";
    }

    public PlanReview(HomeAgent owner,SceneAdvisor.Tip current,String text,long now) {
        if (!issue(text).isEmpty() || now<0 || owner.count()>=HomeAgent.LIMIT)
            throw new IllegalArgumentException("Cannot request a plan");
        agent=owner;
        created=now;
        revision=owner.revision();
        active=owner.activeGoals();
        // Do not disclose an unrelated event even if there is a suggestion on the phone.
        cue=REFERENCE.matcher(normalize(text)).find() ? current : null;
        scene=cue==null ? "NONE" : cue.type.name();
    }

    public boolean current(HomeAgent owner, SceneAdvisor.Tip latest, long now) {
        return unchanged(owner,latest,now) && now-created<60_000;
    }

    /** For re-reading an already checked, structured draft. Never authorizes a request or a reply. */
    public boolean unchanged(HomeAgent owner, SceneAdvisor.Tip latest, long now) {
        return owner==agent && revision==agent.revision() && now>=created && (cue==null || cue==latest);
    }

    public String describe() {
        StringBuilder s=new StringBuilder("正在等候：");
        if (active.isEmpty()) s.append("无");
        for (int i=0;i<active.size();i++) {
            if (i>0) s.append("、");
            s.append(HomeAgent.title(active.get(i)));
        }
        s.append("\n声音线索：");
        if (cue==null) s.append("不提供");
        else s.append(switch (cue.type) {
            case DOOR -> "门口有动静";
            case CLOCK -> "可能有闹钟";
            case BOTH -> "门口和闹钟";
            case UNCERTAIN -> "铃声未分清";
        });
        return s.toString();
    }

    /** Only the user can turn a draft into a running plan. Never trust a server to grant capabilities. */
    public HomeAgent.Plan review(HomeAgent owner,SceneAdvisor.Tip latest,long now,String text,List<Item> items) {
        if (!current(owner,latest,now) || !issue(text).isEmpty() || items==null || items.isEmpty() ||
                items.size()+active.size()>HomeAgent.LIMIT) return null;
        for (Item i:items) if (i==null || (!i.specifiedDuration && i.minutes!=30)) return null;
        HomeAgent.Plan draft=agent.draft(items);
        if (draft==null) return null;
        String s=normalize(text);
        HomeRequest local=HomeRequest.parse(text);
        if (local.understood) {
            local=local.missing(active);
            if (!local.understood || local.items.size()!=items.size()) return null;
            for (Item a:local.items) {
                boolean exact=false;
                for (Item b:items) if (a.goal==b.goal && a.minutes==b.minutes &&
                        a.specifiedDuration==b.specifiedDuration && a.mode==b.mode) exact=true;
                if (!exact) return null;
            }
            return draft;
        }

        EnumSet<Goal> expected=EnumSet.noneOf(Goal.class);
        for (Goal g:Goal.values()) if (VisitIntent.mentions(g,s)) expected.add(g);
        if (REFERENCE.matcher(s).find()) {
            if (cue==null || cue.type==SceneAdvisor.Type.UNCERTAIN) return null;
            if (cue.type!=SceneAdvisor.Type.DOOR) expected.add(Goal.CLOCK);
            if (cue.type!=SceneAdvisor.Type.CLOCK) expected.add(Goal.VISIT);
        }
        if (expected.contains(Goal.FAMILY) || expected.contains(Goal.DELIVERY) ||
                expected.contains(Goal.GUEST) || agent.doorCount()>0) expected.remove(Goal.VISIT);
        expected.removeAll(active);
        if (expected.size()!=items.size()) return null;
        for (Item item:items) if (!expected.remove(item.goal)) return null;
        // Without a precise local parse, explicit parameters must be tied to a single goal.
        // A shared duration on a list of people is ambiguous. Ask for separate instructions.
        boolean once=VisitIntent.explicitOnce(s), repeat=VisitIntent.explicitRepeat(s);
        Matcher times=HomeRequest.durations(s);
        boolean duration=times.find();
        if ((once || repeat || duration) && (items.size()>1 || !active.isEmpty())) return null;
        if (once && repeat) return null;
        int minutes=30;
        if (duration) {
            VisitIntent length=VisitIntent.parse("等家人"+times.group());
            if (!length.understood || !length.specifiedDuration || times.find()) return null;
            minutes=length.minutes;
        }
        Mode mode=once ? Mode.ONCE : repeat ? Mode.RECHECK : Mode.AUTO;
        for (Item item:items) if (item.specifiedDuration!=duration || item.minutes!=minutes || item.mode!=mode) return null;
        return draft;
    }
}
