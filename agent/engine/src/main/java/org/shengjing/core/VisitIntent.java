package org.shengjing.core;

import java.text.Normalizer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses one typed, immediate waiting request into an unconfirmed, non-identifying draft.
 * No input or contact information is retained. This class has no execution methods. */
public final class VisitIntent {
    public enum Goal { DELIVERY, FAMILY, GUEST, VISIT }
    public enum Mode { AUTO, ONCE, RECHECK }

    public final Goal goal;
    public final Mode mode;
    public final int minutes;
    public final boolean specifiedDuration;
    public final boolean understood;
    public final String hint;

    private static final int DEFAULT_MINUTES = 30;
    private static final String UNCLEAR = "请写明要等的来访，例如“等快递半小时”。";
    private static final String TIME = "请只写一个从现在开始的时长，范围为 1 至 120 分钟。";
    private static final String MODE = "请选择只提醒一次，或未确认且再次听到时再提醒一次。";
    private static final String DIGITS = "0-9零〇一二两三四五六七八九十百千万";
    private static final Pattern DURATION = Pattern.compile(
            "([" + DIGITS + "]+)?(个半小时|个半钟头|半个?小时|半个?钟头|个?小时|个?钟头|分钟?|刻钟)");
    private static final Pattern UNSUPPORTED_TIME = Pattern.compile(
            "[0-9]+[.:/]|[-−+~～至到或][" + DIGITS + "]|秒|半天|全天|天后|明天|后天|今晚|明早|"
            + "上午|下午|晚上|早上|中午|凌晨|点钟|[" + DIGITS + "]点|过会儿?再|过[" + DIGITS + "半]|稍后|每隔|每次|一会儿后|"
            + "多长|多久|几分|几小时|十几|数分钟|至少|最多[0-9]+分|以内再|前后|大约|差不多|负|小半|一阵后");
    // Questions and delegated actions are outside a local sound reminder, even
    // when the sentence also contains a valid arrival and a reminder request.
    private static final Pattern OTHER_TASK = Pattern.compile(
            "哪(?!怕)|何时|何处|几点|进度|轨迹|距离|多远|配送状态|到没到|还有多久|什么时候|什么人|什么名|叫什么|什么地方|"
            + "问|打听|询|对讲|回话|传话|留言|转告|捎话|带话|交代|说一声|说一下|放在|放到|放门|"
            + "(?:跟|和|对|向).{1,10}(?:说|讲)|(?:提醒|通知|告诉|叫|喊)(?:他|她|他们|对方|快递员|骑手|外卖员)");
    private static final Pattern CONFLICT = Pattern.compile(
            "移除|关闭|取消|停止|结束|停一下|停掉|别再等|算啦|暂停|撤[回销]|静音|勿扰|关掉|关了|忘掉|作废|算了|禁用|"
            + "发消息|给.+打电话|查|下单|签收|代收|外放|人名|按时|预约|推迟|延长|延后|短信|微信|联系人|物流|号码|单号|取件码|退货|退款|拍照|视频|录像|"
            + "定位|识别|认出|分辨|身份|姓名|名字|人脸|声纹|开门|关门|门(?:给|自动|帮我|替我|给我)?(?:打|推|拉|拧)?开(?!启|始)|打开|开锁|门锁|解锁|监控|录|拍|上传|分享|发给|发送|转发|视频|摄像|手动开|锁门|保存|门禁|报警|设闹|闹钟|叫醒|吃药|来电|电话|天气|"
            + "定时|每|循环|整天|整晚|一直听|地图|地址|直到|已经|刚才|刚刚|刚.{0,12}(?:来|回|到|走|离开)|(?:到家|回来|走开|离开)了[。!！]?$|为什么|怎么|谁|吗|[?？]|播放|测试|学习|音量|回放|录制|重放|删除");
    private static final String ALERT = "(?:提醒|通知|告诉|振动|震动|震|响|提示|叫|喊)我?";
    private static final String ONE = "(?:一|1)(?:次|遍|回|下|声)";
    private static final String ENOUGH = "(?:就好|即可|就够|就行|够了|就可以)";
    private static final Pattern ONCE = Pattern.compile(
            "(?:不要|不用|不需要|无需|不必|别)" + ALERT + "(?:两|二|2|第二)(?:次|回|遍)"
            + "|(?:不要|不用|不需要|无需|不必|别|禁止|不)(?:再)?(?:反复|重复|多次|二次|补|一直|连续|多)(?:" + ALERT + ")?"
            + "|(?:不要|不用|不需要|无需|不必|别)再" + ALERT + "(?:第二[次回])?"
            + "|(?:只要|只用|只需|只|就)(?:给我|要)?(?:" + ALERT + ")?" + ONE
            + "|(?<![再补多复])" + ALERT + "(?:一|1)(?:次|遍|回)(?:就好|即可|就够|就行|够了)?"
            + "|(?<![再补多复])" + ALERT + ONE + ENOUGH
            + "|(?<![再补多醒知示我响震动叫喊诉])" + ONE + ENOUGH);
    private static final Pattern RECHECK = Pattern.compile(
            "(?:再|多|重复|再次|二次|补)(?:给我)?(?:" + ALERT + ")?" + ONE
            + "|(?:再|补|重复|二次|再次)(?:给我)?(?:提醒|通知|提示|叫|喊|振动|震动)我?"
            + "|第二[次回](?:再)?(?:敲门|按铃|门响|响铃)(?:时)?也?" + ALERT);
    private static final Pattern UNSEEN = Pattern.compile(
            "(?:还)?(?:没有|没|未|不)(?:有)?(?:(?:点|点击|按|按下)?(?:已看到|确认)|看到|应声|回应|看见|点开|处理|注意|反应|应答)(?:的话)?");
    private static final Pattern NEGATIVE = Pattern.compile(
            "不|没|未|别|无[需人]|莫|勿|甭|否|拒绝|或者|还是|改成|改为|也许|可能不|再说|待会儿后|再过");
    private static final Pattern DELIVERY = Pattern.compile("快递|外卖|送[餐货水件饭菜]|包裹|配送|跑腿|骑手|饭送|餐送");
    private static final Pattern FAMILY = Pattern.compile(
            "家人|家里人|亲人|家属|爸|爹|妈|奶奶|爷爷|姥|外婆|外公|老伴|爱人|丈夫|妻子|老婆|老公|"
            + "孩子|小孩|儿子|女儿|闺女|孙[子女]|哥哥|姐姐|弟弟|妹妹|(?:我|咱|等|接)[哥姐弟妹]");
    private static final Pattern GUEST = Pattern.compile("客人|访客|朋友|好友|同学|同事|邻居|亲戚|做客|师傅|维修工|客来");
    private static final Pattern VISIT = Pattern.compile("敲门|叩门|门响|门铃|门口|门外|按铃|来访|上门|到访|拜访|有人来|等(?:一?个)?人|来人|有人敲");
    // Vocabulary only. A match does not authorize a household action.
    static boolean mentions(HomeRequest.Goal goal, String text) {
        return switch (goal) {
            case FAMILY -> FAMILY.matcher(text).find();
            case DELIVERY -> DELIVERY.matcher(text).find();
            case GUEST -> GUEST.matcher(text).find();
            case VISIT -> VISIT.matcher(text).find();
            case CLOCK -> text.matches(".*(?:闹钟|闹铃|定时器|计时器).*");
        };
    }
    static boolean explicitOnce(String text) { return ONCE.matcher(text).find(); }
    static boolean explicitRepeat(String text) { return RECHECK.matcher(text).find(); }

    private static final Pattern WAIT = Pattern.compile(
            "等|来|到|回|送|通知|提醒|提示|喊我|叫我|关注|注意|留意|留神|留心|盯|听|守|看|敲|门响|门铃响|收快递|按门铃|有人敲|有人按|有客人");

    private VisitIntent(Goal goal, Mode mode, int minutes, boolean specified, boolean understood, String hint) {
        this.goal = goal;
        this.mode = mode;
        this.minutes = minutes;
        this.specifiedDuration = specified;
        this.understood = understood;
        this.hint = hint;
    }

    private static VisitIntent reject(String hint) {
        return new VisitIntent(Goal.VISIT,Mode.AUTO,DEFAULT_MINUTES,false,false,hint);
    }

    public static VisitIntent parse(String text) {
        if (text == null || text.isEmpty()) return reject(UNCLEAR);
        if (text.length() > 96) return reject("请用一句简短的话说明等谁、等多久。");
        String request = Normalizer.normalize(text,Normalizer.Form.NFKC).replaceAll("[\\s\\p{Z}]","");
        if (OTHER_TASK.matcher(request).find())
            return reject("这里只能留意门口的声音，不能查询进度、传话或确认来人身份。");
        // A visit is the unit of one cue. Repeating by time or by individual
        // knocks is still unsupported. Do not erase an unqualified “每次”.
        request = request.replaceAll("同一(?:次|趟|回)(?:的)?(?=来访|访客|客人|敲门|门铃)","")
                .replaceAll("(补|再给我)(?:个|一个)(?=提醒|通知|提示)","$1")
                .replaceAll("俩(?=小时|钟头|分钟|刻钟)", "两")
                .replaceAll("每(?:一?拨|一?位|一?个)(?=客人|来访者|访客)|每次(?=有人来|来人|来访)", "")
                .replaceAll("(?:这|就这)几分钟[,、]?(?=[" + DIGITS + "]+分钟)", "")
                .replaceAll("(提醒|通知|提示|叫|喊)过我", "$1我");
        if (CONFLICT.matcher(request).find()) return reject("这里只能准备来访等候。未更改任何设置。");
        if (UNSUPPORTED_TIME.matcher(request).find()) return reject(TIME);
        Matcher times = DURATION.matcher(request);
        boolean specified = times.find();
        int duration = DEFAULT_MINUTES;
        if (specified) {
            duration = minutes(times.group(1),times.group(2));
            int start = times.start(), end = times.end();
            if (duration < 1 || duration > 120 || times.find()
                    || request.substring(end).matches("^(?:以后|之后|过后|后|前|多|左右|半|至|到|以上|以下|[~.0-9]).*")) return reject(TIME);
            request = request.substring(0,start)+request.substring(end).replaceFirst("^(?:之内|以内|内)","");
        }
        request = request.replaceAll("[,。!、;:]+","").replaceAll("第[一1]次(?=(?:" + ALERT + ")?(?:还)?(?:没|未))","")
                .replaceAll("(没看到|没看见|未确认|没确认)(?:就)?要再","$1再");
        // Negation of a second cue only counts as ONCE after an explicit request for the first.
        request = request.replaceAll("未来|听不清|听不见|听力不好|没带钥匙|忘带钥匙|怕漏[听接掉了]?","")
                .replaceAll("有没有人","有人");
        if (request.matches(".*(?:不要|不用|不需要|无需|不必|别)再" + ALERT + "(?:了|啦|吧)?$")
                && !Pattern.compile("(?:提醒|通知|提示|振动|震|叫|喊|告诉).*(?:不要|不用|不需要|无需|不必|别)再").matcher(request).find())
            return reject(MODE);
        boolean once = ONCE.matcher(request).find();
        request = ONCE.matcher(request).replaceAll("提醒");
        boolean recheck = RECHECK.matcher(request).find();
        request = RECHECK.matcher(request).replaceAll("提醒");
        if (recheck) request = UNSEEN.matcher(request).replaceAll("")
                .replaceAll("[他她]?(?:又|再)次?(响|敲|按)(?:了)?(?:一遍)?", "$1")
                .replaceAll("的话|第二回|第二次敲门","");
        if (once && recheck || request.matches(".*(?:次|遍|反复|重复|连续|一直震|一直提醒|持续提醒|一直通知|再响).*")) return reject(MODE);
        if (NEGATIVE.matcher(request).find()) return reject("没有新建等候。需要等人时，请直接说明来访需求。");
        if (request.matches(".*(?:[0-9]|半|小时|秒|分钟|刻钟|钟头|[一二两三四五六七八九十百]个?钟|点半).*")) return reject(TIME);
        boolean delivery = DELIVERY.matcher(request).find();
        boolean family = FAMILY.matcher(request).find();
        boolean guest = GUEST.matcher(request).find();
        int goals = (delivery ? 1 : 0)+(family ? 1 : 0)+(guest ? 1 : 0);
        if (goals > 1) return reject("一次只能等一类来访，请选择这次要等的人。");
        if ((goals == 0 && !VISIT.matcher(request).find()) || !WAIT.matcher(request).find()
                || VisitIntentWeights.score(request) < 0) return reject(UNCLEAR);
        Goal goal = delivery ? Goal.DELIVERY : family ? Goal.FAMILY : guest ? Goal.GUEST : Goal.VISIT;
        Mode mode = once ? Mode.ONCE : recheck ? Mode.RECHECK : Mode.AUTO;
        String hint = specified ? "请核对等候时间和提醒方式，确认后才会开始。"
                : "没有指定时长，建议先等候 30 分钟。确认后才会开始。";
        return new VisitIntent(goal,mode,duration,specified,true,hint);
    }

    private static int minutes(String number, String unit) {
        if ("个半小时".equals(unit) || "个半钟头".equals(unit)) return "一".equals(number) || "1".equals(number) ? 90 : -1;
        if (unit.startsWith("半")) return number == null ? 30 : -1;
        if (number == null) return -1;
        int n = chineseOrArabic(number);
        if ("刻钟".equals(unit)) return n*15;
        return unit.startsWith("分") ? n : n*60;
    }

    private static int chineseOrArabic(String n) {
        if (n.matches("[0-9]{1,3}")) return Integer.parseInt(n);
        if (n.equals("两")) return 2;
        if (n.equals("一百")) return 100;
        if (n.matches("一百[零〇][一二三四五六七八九]")) return 100+digit(n.charAt(3));
        if (n.startsWith("一百") && n.substring(2).matches("[一二]十[一二三四五六七八九]?"))
            return 100+chineseOrArabic(n.substring(2));
        if (n.matches("[一二三四五六七八九]")) return digit(n.charAt(0));
        if (!n.matches("[一二三四五六七八九]?十[一二三四五六七八九]?")) return -1;
        int ten = n.indexOf('十');
        int tens = ten == 0 ? 1 : digit(n.charAt(0));
        return tens*10+(ten+1<n.length() ? digit(n.charAt(ten+1)) : 0);
    }

    private static int digit(char c) { return "零一二三四五六七八九".indexOf(c); }
}
