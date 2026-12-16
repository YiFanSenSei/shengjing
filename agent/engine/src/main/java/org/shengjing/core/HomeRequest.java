package org.shengjing.core;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.shengjing.core.VisitIntent.Mode;

/** An atomic, local draft. The result has no input text, identifiers or execution privileges. */
public final class HomeRequest {
    public enum Goal { FAMILY, DELIVERY, GUEST, VISIT, CLOCK }

    public static final class Item {
        public final Goal goal;
        public final int minutes;
        public final boolean specifiedDuration;
        public final Mode mode;
        public final boolean specifiedMode;

        public Item(Goal goal, int minutes, boolean specifiedDuration, Mode mode) {
            this(goal,minutes,specifiedDuration,mode,mode!=Mode.AUTO);
        }

        private Item(Goal goal, int minutes, boolean specifiedDuration, Mode mode, boolean specifiedMode) {
            if (goal == null || mode == null || minutes < 1 || minutes > 120 ||
                    (goal == Goal.CLOCK && mode != Mode.AUTO))
                throw new IllegalArgumentException("Invalid household task");
            this.goal = goal;
            this.minutes = minutes;
            this.specifiedDuration = specifiedDuration;
            this.mode = mode;
            this.specifiedMode = specifiedMode;
        }

        /** An explicit AUTO choice must not be replaced by an earlier ONCE preference. */
        public Item withMode(Mode selected) { return new Item(goal,minutes,specifiedDuration,selected,true); }
        public Item withMinutes(int value) { return new Item(goal,value,true,mode,specifiedMode); }
    }

    public final boolean understood;
    public final String hint;
    public final List<Item> items;

    private HomeRequest(List<Item> plans, String message) {
        items = Collections.unmodifiableList(new ArrayList<>(plans));
        understood = !items.isEmpty();
        hint = message;
    }

    private static HomeRequest reject(String message) {
        return new HomeRequest(Collections.emptyList(),message);
    }

    /** Compute a delta, never reinterpret a change to a running task as a new one. */
    public HomeRequest missing(List<Goal> active) {
        if (!understood || active.isEmpty()) return this;
        List<Item> add = new ArrayList<>();
        for (Item item:items) {
            boolean covered=active.contains(item.goal) || (item.goal==Goal.VISIT &&
                    (active.size()>1 || active.get(0)!=Goal.CLOCK));
            if (!covered) add.add(item);
            else if (item.specifiedDuration || item.specifiedMode)
                return reject("正在留意的任务另有时间或提醒要求。请先单独调整，其他任务还没添加。");
        }
        if (add.isEmpty()) return reject("这些事已经在留意，结束时间不变。需要多等一会儿时，可以写「再等十分钟」。");
        if (add.size()+active.size()>HomeAgent.LIMIT) return reject(MAX);
        return new HomeRequest(add,"正在等候的任务不变，请核对新增的安排。");
    }

    private static final String EXAMPLE = "请分开写清每件事，例如“等家人半小时，留意闹钟20分钟”，也可以直接点选。";
    private static final String CLOCK_HELP = "只能留意已有闹钟或计时器的响声，不能设置闹钟或到点提醒。请改写或直接点选。";
    private static final String TIME_HELP = "每件事只写一个从现在起的时长，范围为 1 至 120 分钟。";
    private static final String MAX = "最多同时安排三件事，请分开安排。";
    private static final String ACTION = "这里只能留意来访或已有闹钟的声音。不能识别人员、代办或控制设备。请重新选择。";
    // These closed, present-tense descriptions are context, never commands. Never
    // discard a free-form prefix, a time, a goal, a negation or an unknown clause.
    private static final Pattern INTRO = Pattern.compile(
            "^我(?:(?:正在|正|在)(?:厨房里?)?(?:做饭|炒菜|做菜|洗碗|洗衣服|打扫卫生|看电视|洗澡|洗头|休息)"
            + "|戴着耳机|听不太清(?:楚)?|去洗个澡)[,;。]");
    private static final Pattern OTHER = Pattern.compile(
            "识别|是谁|什么人|名字|身份|人脸|声纹|报警|开门|开锁|关门|解锁|门锁|门禁|打开|录像|拍照|录音|摄像|"
            + "发送|发给|签收|传话|转告|微信|短信|电话|下单|联系|查询|查快递|吃药|煤气|燃气|火灾|烟雾|关火");
    private static final Pattern DURATION = Pattern.compile(
            "[0-9零〇一二两俩三四五六七八九十百千万]*(?:个半小时|个半钟头|半个?小时|半个?钟头|个?小时|个?钟头|分钟?|刻钟)");
    private static final String PREFIX = "(?:(?:请|麻烦|帮忙|帮我|替我|给我|我在|我要|想要|我想|我需要|我|给|让我|一起)){0,4}";
    private static final String VERB = "(?:等候?|留意|注意|关注|留心|留神|监听|听听|听着|听|看着|盯着|看)";
    private static final String TIMER = "(?:闹钟|闹铃|计时器|定时器)";
    private static final Pattern HAS_CLOCK = Pattern.compile(TIMER);
    private static final String CLOCK_NOUN = "(?:已有的?|原有的?)?(?:(?:家里|外面|厨房|卧室|客厅|桌上|外部|手机|床头|烤箱|做饭|煮饭|屋里)的?)?(?:已有的?|原有的?)?"
            + TIMER + "(?:的?(?:响声|声音|铃声|声))?";
    private static final String NOTIFY = "(?:提醒|提示|通知|告诉|叫|喊)我(?:一声|一下)?";
    private static final Pattern CLOCK = Pattern.compile(PREFIX + "(?:"
            + "(?:等候?|留意|注意|关注|留心|留神|监听|听听|听着|听|盯着)(?:一下|一下子|点|下)?" + CLOCK_NOUN
            + "(?:响起?|响铃)?(?:时|了)?(?:就?" + NOTIFY + ")?"
            + "|(?:听到|听见)?" + CLOCK_NOUN + "(?:响起?|响铃)(?:时|了|的时候)?就?" + NOTIFY
            + ")(?:吧|啊|呀)?");
    private static final Pattern NEW_CLAUSE = Pattern.compile(
            "(?:[,;。!、]?(?:同时|以及|另外|还要|还有|顺便|并且|和|跟|并(?=" + PREFIX + VERB + ")|再(?=" + PREFIX + VERB + ")|也(?=" + PREFIX + VERB + "))|[,;。!、])");
    private static final Pattern VISITOR = Pattern.compile(
            "家里人|家人|亲人|家属|爸爸?|爹|妈妈?|奶奶|爷爷|姥姥|姥爷|外婆|外公|老伴|爱人|丈夫|妻子|老婆|老公|"
            + "孩子|小孩|儿子|女儿|闺女|孙[子女]|哥哥?|姐姐?|弟弟?|妹妹?|快递员?|外卖员?|送(?:快递|外卖|包裹|[餐货水件饭菜])(?:的|员)?|包裹|配送员?|跑腿|骑手|"
            + "客人|访客|老?朋友|好友|同学|同事|邻居|亲戚|维修师傅|师傅|维修工|门口|敲门声?|叩门声?|门铃声?|门外|按铃|来访者?|有人来|有人敲门|来人|有人按铃|有人按门铃|人");
    // Only understood constituents may follow a complete goal. Arbitrary extra clauses
    // must not disappear through the more permissive single-visit classifier.
    private static final String MODIFIERS = "(?:别|不要|不用|不需要|无需|不必|没|没有|未|还|我|给我|再|反复|重复|连续|一直|"
            + "提醒|提示|通知|叫|喊|告诉|振动|震动|震|多|补|确认|看到|看见|点开|回应|注意|只要|只需|只|就|"
            + "一次|一下|一遍|一回|一声|1次|1回|1遍|1下|1声|个|的话|时|就好|好|够了|行|即可|可以|如果|请|"
            + "又|响起|响|铃|敲门|按铃|按门铃|门铃|门响|敲|了|后|的时候|同一次来访|要是|点|按|一趟|漏看|就行|应答|应声|听到|听见|有人|也|他|她|你|呢|需要|还要)";
    private static final Pattern MODIFIER = Pattern.compile(MODIFIERS + "++");
    // One complete upcoming arrival followed by a separate duration. Avoid guessing
    // which visitor a free-form trailing instruction or an omitted verb refers to.
    private static final Pattern UPCOMING = Pattern.compile(
            "(?:(?:一会儿?|待会儿?|等会儿?)?有人送(外卖|快递|包裹)|(" + VISITOR.pattern() + ")"
            + "(?:马上|就快|快要|快|就要|一会儿?|待会儿?)(?:上门|到家|进门|过来|回来|来|到)了?)"
            + "," + PREFIX + "(?:留意|留心|注意|等候|等)(" + DURATION.pattern() + ")"
            + "(," + MODIFIERS + "++)?(?=$|[,;。!]" + PREFIX + VERB + ")");
    private static final Pattern START = Pattern.compile(PREFIX + VERB + "(?:一下|点|下|着)?(?:我们家|我家(?!人)|我的|我|家里的|家门口的|个|一个)?");
    private static final Pattern JOINED = Pattern.compile("[、,]?(?:和|跟|以及)|、");
    private static final Pattern ADD = Pattern.compile("^(?:请)?(?:帮我)?(?:再加上?|补上|再添上?)(?="+VISITOR.pattern()+"|"+CLOCK_NOUN+")");
    private static final Pattern TIME_WORDS = Pattern.compile("[0-9]|半|分钟|钟头|小时|刻钟|以后|之后|点|今晚|明天|明早|每天|[早晚]上|秒");

    private static boolean visitShape(String raw) {
        Matcher start = START.matcher(raw);
        int i = start.lookingAt() ? start.end() : 0;
        Matcher target = VISITOR.matcher(raw).region(i,raw.length());
        if (!target.lookingAt()) return false;
        String suffix = raw.substring(target.end()).replaceFirst("^(?:快要|快|马上|就要|将要|要|放学|下班)?(?:回家|到家|回来|来访|过来|上门|来了|到了|来|到|敲门|按门铃)?(?:时|了)?","")
                .replaceFirst("(?:吧|啊|呀)$","");
        return suffix.isEmpty() || MODIFIER.matcher(suffix).matches();
    }

    /** Parse all clauses or reject the whole request. A missing duration is a suggestion only. */
    static boolean unsupportedAction(String s) {
        return OTHER.matcher(s).find() || (HAS_CLOCK.matcher(s).find() &&
                s.matches(".*(?:设|定个|定一个|调个|调一个|创建|新增|开启|启动|叫醒|倒计时|到点|请在|之后|后再|播放).*"));
    }

    static Matcher durations(String s) { return DURATION.matcher(s); }

    static Goal exactTarget(String label) {
        if (label.matches(CLOCK_NOUN)) return Goal.CLOCK;
        if (!VISITOR.matcher(label).matches()) return null;
        for (Goal goal:Goal.values()) if (VisitIntent.mentions(goal,"等"+label)) return goal;
        return null;
    }

    /** A shared final duration after two named goals needs a human choice before drafting. */
    public static final class TimeQuestion {
        public final Goal first, second;
        public final int minutes;

        private TimeQuestion(Goal a,Goal b,int time) {
            first=a;second=b;minutes=time;
        }

        public List<Item> assign(boolean toFirst,boolean toSecond) {
            if (!toFirst && !toSecond) throw new IllegalArgumentException("Choose a duration target");
            return Arrays.asList(new Item(first,toFirst ? minutes : 30,toFirst,Mode.AUTO),
                    new Item(second,toSecond ? minutes : 30,toSecond,Mode.AUTO));
        }
    }

    /** Restrict clarification to two complete nouns and one duration. Never trim unknown requests. */
    public static TimeQuestion timeQuestion(String text,List<Goal> active) {
        if (text==null || text.length()>180 || active.size()+2>HomeAgent.LIMIT) return null;
        String s=Normalizer.normalize(text,Normalizer.Form.NFKC).replaceAll("[\\p{Zs}\\t]","")
                .replaceFirst("[。!]$","");
        Matcher time=DURATION.matcher(s);
        if (!time.find() || time.end()!=s.length()) return null;
        String nouns=s.substring(0,time.start());
        Matcher start=START.matcher(nouns);
        if (!start.lookingAt()) return null;
        Matcher join=JOINED.matcher(nouns);
        if (!join.find(start.end())) return null;
        Goal a=exactTarget(nouns.substring(start.end(),join.start()));
        Goal b=exactTarget(nouns.substring(join.end()));
        if (a==null || b==null || a==b || active.contains(a) || active.contains(b)) return null;
        HomeRequest both=parse(nouns);
        if (both.items.size()!=2 || both.items.get(0).goal!=a || both.items.get(1).goal!=b) return null;
        VisitIntent duration=VisitIntent.parse("等家人"+time.group());
        return duration.understood && duration.specifiedDuration ? new TimeQuestion(a,b,duration.minutes) : null;
    }

    public static HomeRequest parse(String text) {
        if (text == null || text.length() > 180) return reject(EXAMPLE);
        String s = Normalizer.normalize(text,Normalizer.Form.NFKC).replaceAll("[\\r\\n]+",";")
                .replaceAll("[\\s\\p{Z}]","").replaceFirst("[。!]$","");
        if (s.isEmpty()) return reject(EXAMPLE);
        s = s.replace("闹钟或计时器","闹钟").replace("快递或外卖","快递");
        if (OTHER.matcher(s).find()) return reject(ACTION);
        if (unsupportedAction(s)) return reject(CLOCK_HELP);
        s=INTRO.matcher(s).replaceFirst("");
        Matcher upcoming=UPCOMING.matcher(s);
        if (upcoming.lookingAt()) {
            String target=upcoming.group(1)!=null ? upcoming.group(1) : upcoming.group(2);
            s="等"+target+upcoming.group(3)+(upcoming.group(4)==null ? "" : upcoming.group(4))
                    +s.substring(upcoming.end());
        }
        // A standalone addition has no impact on the deadline of a goal already being watched.
        s=ADD.matcher(s).replaceFirst("留意");

        // Only a leading adverb of simultaneity can be dropped. Do not strip
        // an unknown first action merely because there is also a supported one.
        s = s.replaceFirst("^(" + PREFIX + ")(?:同时|一并)(?=" + PREFIX + VERB + ")","$1");
        List<String> parts = new ArrayList<>();
        List<Boolean> joined = new ArrayList<>();
        Matcher splitter = NEW_CLAUSE.matcher(s);
        int from = 0;
        String separator = "";
        while (true) {
            boolean found = splitter.find();
            String part = s.substring(from,found ? splitter.start() : s.length());
            if (part.isEmpty()) return reject(EXAMPLE);
            if (separator.equals(",") && MODIFIER.matcher(part).matches() && !parts.isEmpty()
                    && part.matches(".*(?:提醒|通知|提示|告诉|振动|震|叫|喊|反复|重复).*")) {
                int last = parts.size()-1;
                parts.set(last,parts.get(last)+","+part);
            } else {
                if (parts.size() == 3) return reject(MAX);
                parts.add(part);
                joined.add(JOINED.matcher(separator).matches());
            }
            if (!found) break;
            separator = splitter.group();
            from = splitter.end();
        }

        List<Item> items = new ArrayList<>();
        EnumSet<Goal> goals = EnumSet.noneOf(Goal.class);
        for (int i = 0; i < parts.size(); i++) {
            String part = parts.get(i);
            Matcher time = DURATION.matcher(part);
            boolean specified = time.find();
            int minutes = 30;
            String plain = part;
            if (specified) {
                String token = time.group();
                // Delegate number conversion and range limits to the same phone parser.
                VisitIntent length = VisitIntent.parse("等家人"+token);
                if (!length.understood || !length.specifiedDuration) return reject(TIME_HELP);
                minutes = length.minutes;
                plain = part.substring(0,time.start()).replaceFirst("(?:接下来|未来|从现在起|这)$","")
                        + part.substring(time.end()).replaceFirst("^(?:之内|以内|内|的)","");
                if (time.find()) return reject(TIME_HELP);
            }
            boolean implicit = joined.get(i) && (VISITOR.matcher(plain).matches() || plain.matches(CLOCK_NOUN));
            if (joined.get(i) && !implicit && plain.indexOf(',')>=0 &&
                    VISITOR.matcher(plain.substring(0,plain.indexOf(','))).matches())
                return reject("提醒偏好可能对应多个目标，请为每项单独说明。");
            if (implicit) {
                if (specified || items.get(i-1).specifiedDuration || items.get(i-1).mode != Mode.AUTO)
                    return reject("并列目标的时长不明确，请分别写出每件事和时长。");
                plain = "等" + plain;
                part = plain;
            }

            Item next;
            if (HAS_CLOCK.matcher(plain).find()) {
                if (!CLOCK.matcher(plain.replace(",","")).matches()) return reject(CLOCK_HELP);
                next = new Item(Goal.CLOCK,minutes,specified,Mode.AUTO);
            } else {
                String compact = plain.replace(",","");
                if (!visitShape(compact)) return reject(TIME_WORDS.matcher(plain).find() ? TIME_HELP : EXAMPLE);
                VisitIntent v = VisitIntent.parse(part);
                if (!v.understood) return reject(v.hint);
                if (v.minutes != minutes || v.specifiedDuration != specified) return reject(TIME_HELP);
                next = new Item(Goal.valueOf(v.goal.name()),minutes,specified,v.mode);
            }
            if (!goals.add(next.goal)) return reject("同一种任务只需要安排一次，请合并重复的目标。");
            if (goals.contains(Goal.VISIT) && goals.size() > (goals.contains(Goal.CLOCK) ? 2 : 1))
                return reject("来访等候已经留意门口。请保留具体来访目标，或只选留意门口。");
            items.add(next);
        }
        return new HomeRequest(items,"请逐项核对目标和时长。确认后同时开始。");
    }
}
