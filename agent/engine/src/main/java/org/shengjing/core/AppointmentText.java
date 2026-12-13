package org.shengjing.core;

import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Extract one wall time or a relative change. No original message, contact, or execution authority. */
public final class AppointmentText {
    public static final int LIMIT=320;
    public enum Kind {
        REPAIR("上门服务",HomeRequest.Goal.GUEST,"维修|师傅|安装|修理|修空调|保洁|检修|上门服务"),
        FAMILY("家人",HomeRequest.Goal.FAMILY,"家人|爸|妈|奶奶|爷爷|儿子|女儿|哥哥|姐姐|弟弟|妹妹|爱人|回家|到家"),
        PARCEL("快递或外卖",HomeRequest.Goal.DELIVERY,"快递|外卖|配送|派件|送餐|送货|骑手|包裹");
        public final String title;
        public final HomeRequest.Goal goal;
        private final Pattern words;
        Kind(String title,HomeRequest.Goal goal,String pattern){
            this.title=title;this.goal=goal;words=Pattern.compile(pattern);
        }
    }
    public record Draft(Kind kind,LocalDate day,LocalTime time,int delta,boolean change) {
        public long target(long now,long original,ZoneId zone){
            if(delta!=0)return original<=0 ? -1 : original+delta*60_000L;
            LocalDate date=day!=null?day:Instant.ofEpochMilli(original>0?original:now).atZone(zone).toLocalDate();
            return resolve(date,time,zone);
        }
    }
    private AppointmentText(){}
    public static long resolve(LocalDate day,LocalTime time,ZoneId zone){
        var local=day.atTime(time);
        var offsets=zone.getRules().getValidOffsets(local);
        // Do not silently shift a skipped local hour or guess between two occurrences.
        return offsets.size()==1 ? local.toInstant(offsets.get(0)).toEpochMilli() : -1;
    }
    public static boolean future(long now,long at){
        return at>now && at%60_000==0 && at-now<=31L*86_400_000;
    }

    private static final String N="(?:[0-9]{1,2}|[零〇一二两三四五六七八九十]{1,3})";
    private static final Pattern DAY=Pattern.compile(
            "今天|今日|明天|明日|后天|今晚|明晚|今早|明早|(?<!\\d)(?:(\\d{4})[-/年])?(\\d{1,2})[-/月](\\d{1,2})(?:日|号)?(?!\\d)");
    private static final Pattern CLOCK=Pattern.compile(
            "(?<![0-9零〇一二两三四五六七八九十])("+N+")(?:点|时|:)(半|一刻|三刻|"+N+")?分?(?![0-9零〇一二两三四五六七八九十])");
    private static final Pattern PERIOD=Pattern.compile("凌晨|清晨|早上|上午|中午|下午|傍晚|晚上|晚间|今晚|明晚|今早|明早");
    private static final Pattern MOVE=Pattern.compile(
            "(推迟|延后|延迟|往后推|提前|推后|晚到|晚|迟到|迟)(?:了|大约|约)?"
            +"(?:半个?小时|("+N+")个?小时(?:半|("+N+")分(?:钟)?)?|("+N+")分钟)");
    private static final Pattern CHANGE=Pattern.compile("另约|改约|改成|改到|改为|改在|改期|更改|调整到|推迟|提前|延后|延迟|推后");
    private static final Pattern UNCLEAR=Pattern.compile(
            "取消|不来|不去|不用|不再|不必|不要|改天|待定|不是|无法|作废|没法|不能|不送|不需要|不方便|昨天|昨日|昨晚|前天|大后天|上周|下周|星期|周[一二三四五六日天]|[上下]午[或和]|"
            +"[?？]|[至~～][0-9一二两三四五六七八九十]|(?:点|时|半|分|\\d)到[0-9一二两三四五六七八九十]|"
            +"[0-9]+:[0-9]+:|[0-9]+[.][0-9]+|[0-9]{1,2}号|\\d{1,2}日(?!期)|[0-9]+(?:AM|PM)|[一二两三四五六七八九十]月");

    /** Null means the user should pick a time manually, never an implicit default. */
    public static Draft parse(String raw,LocalDate today){
        if(raw==null || raw.length()>LIMIT || today==null)return null;
        String s=Normalizer.normalize(raw,Normalizer.Form.NFKC)
                .replaceAll("(?<=\\d)[\\s\\p{Z}]+(?=\\d)",",").replaceAll("[\\s\\p{Z}]+","");
        if(s.isEmpty() || s.length()>LIMIT || s.matches(".*[\\p{Cc}\\p{Cf}].*"))return null;
        Kind kind=null;
        for(Kind candidate:Kind.values())if(candidate.words.matcher(s).find()){
            if(kind!=null)return null;
            kind=candidate;
        }
        Matcher date=DAY.matcher(s);
        LocalDate day=null;
        String rest=s;
        if(date.find()){
            String value=date.group();
            try{
                if(date.group(2)==null){
                    day=today.plusDays(value.equals("后天")?2:value.startsWith("明")?1:0);
                }else{
                    int year=date.group(1)==null ? today.getYear() : Integer.parseInt(date.group(1));
                    day=LocalDate.of(year,Integer.parseInt(date.group(2)),Integer.parseInt(date.group(3)));
                }
            }catch(DateTimeException invalid){return null;}
            if(!PERIOD.matcher(value).matches())rest=s.substring(0,date.start())+" "+s.substring(date.end());
            if(date.find())return null;
        }
        if(UNCLEAR.matcher(rest).find() || s.contains("大后天"))return null;
        Matcher move=MOVE.matcher(s);
        if(move.find()){
            if(day!=null || CLOCK.matcher(s).find())return null;
            for(int i=2;i<=4;i++)if(move.group(i)!=null && number(move.group(i))<0)return null;
            int amount=move.group(2)!=null?number(move.group(2))*60+
                    (move.group().endsWith("半")?30:move.group(3)!=null?number(move.group(3)):0):
                    move.group(4)!=null?number(move.group(4)):30;
            if(move.group(1).equals("提前"))amount=-amount;
            String extra=s.substring(0,move.start())+s.substring(move.end());
            if(amount==0 || Math.abs(amount)>180 || move.find() || extra.contains("小时") ||
                    extra.contains("分钟") || extra.matches(".*[0-9一二两三四五六七八九十]分.*"))return null;
            return new Draft(kind,null,null,amount,true);
        }
        Matcher clock=CLOCK.matcher(rest);
        if(!clock.find())return null;
        String token=clock.group(),mins=clock.group(2);
        int h=number(clock.group(1));
        int m=mins==null?0:mins.equals("半")?30:mins.equals("一刻")?15:mins.equals("三刻")?45:number(mins);
        if(h<0 || h>=24 || m<0 || m>=60 || token.contains(":") && (mins==null || !mins.matches("\\d{2}")))return null;
        if(clock.find())return null;
        Matcher period=PERIOD.matcher(s);
        if(period.find()){
            String p=period.group();
            if(period.find() || h>12)return null;
            switch(p){
                case "下午","傍晚","晚上","晚间","今晚","明晚" -> {
                    if(h==0 || h==12)return null;
                    h+=12;
                }
                case "中午" -> {
                    if(h==1 || h==2)h+=12;
                    else if(h!=11 && h!=12)return null;
                }
                default -> {if(h==12)return null;}
            }
        }else if(!token.contains(":") && h>0 && h<12)return null;
        return new Draft(kind,day,LocalTime.of(h,m),0,CHANGE.matcher(s).find());
    }
    private static int number(String s){
        if(s.matches("[0-9]+"))return Integer.parseInt(s);
        s=s.replace('两','二').replace('〇','零');
        int ten=s.indexOf('十');
        String digits="零一二三四五六七八九";
        if(ten<0)return s.length()==1?digits.indexOf(s.charAt(0)):
                s.length()==2 && s.charAt(0)=='零'?digits.indexOf(s.charAt(1)):-1;
        if(ten>1 || s.length()>ten+2 || ten!=s.lastIndexOf('十'))return -1;
        int high=ten==0?1:digits.indexOf(s.charAt(0));
        int low=ten==s.length()-1?0:digits.indexOf(s.charAt(ten+1));
        return high<=0 || low<0?-1:high*10+low;
    }
}
