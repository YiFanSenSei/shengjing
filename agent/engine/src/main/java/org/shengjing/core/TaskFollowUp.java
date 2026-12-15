package org.shengjing.core;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.shengjing.core.HomeAgent.Adjustment;
import org.shengjing.core.HomeAgent.Task;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.VisitIntent.Mode;

/**
 * Local-only change to one existing wait. Does not use sound, names, gender or a
 * guessed "last visitor". A pronoun filters to visits and the user resolves ties.
 * Stores only the matched tasks and numeric change until the confirmation screen.
 */
public final class TaskFollowUp {
    private static final Pattern CHANGE=Pattern.compile(
            "延长|缩短|加长|再等|多等|少等|续等|继续等|延后|推迟|改成|改为|改到|调成|调整|再加(?:上)?[零〇一二两三四五六七八九十百半几会0-9]");
    private static final Pattern MOVE=Pattern.compile(
            "(延长|缩短|加长|再等|多等|少等|续等|继续等|再加)(?:上)?");
    private static final Pattern VAGUE=Pattern.compile("(?:一会儿?|会儿?|一点儿?|一些|几分钟)$");
    private static final Pattern STRATEGY=Pattern.compile(
            "(.*?)(?:改成|改为|调成)(只提醒一次|仅提醒一次|自动安排|自动提醒|允许补一次|允许补提醒)");
    private static final Pattern PEOPLE=Pattern.compile("他|她|他们|她们|那个人|这个人|那位|这位");
    private static final Pattern ELLIPSIS=Pattern.compile("这项|那项|这个|那个|这件事|那件事|它|这一个|那一个|这一项|那一项");
    private static final String HELP="只能调整正在等候的一项。可以写「把家人的等候延长十分钟」或「快递改为只提醒一次」。";

    public final List<Task> candidates;
    public final int deltaMinutes;
    public final Mode selectedMode;
    public final String hint;
    private final HomeAgent owner;
    private final long revision;
    private final int direction;

    private TaskFollowUp(HomeAgent agent,List<Task> matches,int delta,int direction,Mode mode,String explanation) {
        owner=agent;
        revision=agent.revision();
        candidates=Collections.unmodifiableList(matches);
        deltaMinutes=delta;
        this.direction=direction;
        selectedMode=mode;
        hint=explanation;
    }

    private static TaskFollowUp reject(HomeAgent agent,String message) {
        return new TaskFollowUp(agent,Collections.emptyList(),0,0,null,message);
    }

    public static boolean isChange(String text) {
        return text!=null && CHANGE.matcher(text).find();
    }

    /** Null means this isn't a modification. An empty candidate list is a refusal, never a new plan. */
    public static TaskFollowUp parse(HomeAgent agent,String text) {
        if (text==null) return null;
        if (text.length()>180) return reject(agent,"请用简短的一句话说明要调整哪一项。");
        String s=Normalizer.normalize(text,Normalizer.Form.NFKC).replaceAll("[\\p{Zs}\\t]","")
                .replaceFirst("[。!]$","");
        if (!isChange(s)) return null;
        if (s.indexOf('?')>=0 || HomeRequest.unsupportedAction(s)) return reject(agent,HELP);
        s=s.replaceFirst("^(?:麻烦|请)?(?:帮我|给我|替我)?(?:把|将)?","");
        int delta=0,direction=0;
        Mode mode=null;
        String label;
        Matcher strategy=STRATEGY.matcher(s);
        if (strategy.matches()) {
            label=strategy.group(1);
            String policy=strategy.group(2);
            mode=policy.startsWith("自动") ? Mode.AUTO : policy.startsWith("允许") ? Mode.RECHECK : Mode.ONCE;
        } else {
            Matcher vague=VAGUE.matcher(s),duration=HomeRequest.durations(s);
            boolean ask=vague.find();
            if (!ask && (!duration.find() || duration.end()!=s.length())) return reject(agent,HELP);
            String action=s.substring(0,ask ? vague.start() : duration.start());
            Matcher move=MOVE.matcher(action);
            if (!move.find() || (move.start()!=0 && move.end()!=action.length())) return reject(agent,HELP);
            String verb=move.group(1);
            int sign="少等".equals(verb) || "缩短".equals(verb) ? -1 : 1;
            if (ask) direction=sign;
            else {
                VisitIntent length=VisitIntent.parse("等家人"+duration.group());
                if (!length.understood || !length.specifiedDuration) return reject(agent,HELP);
                delta=sign*length.minutes;
            }
            label=move.start()==0 ? action.substring(move.end()) : action.substring(0,move.start());
        }
        label=label.replaceFirst(",$","").replaceFirst("(?:的)?(?:等候|等待|提醒)(?:时间|时长|方式)?$","");
        boolean person=PEOPLE.matcher(label).matches();
        boolean open=label.isEmpty() || ELLIPSIS.matcher(label).matches();
        Goal goal=open || person ? null : HomeRequest.exactTarget(label);
        if (goal==null && !open && !person) return reject(agent,HELP);
        List<Task> matches=new ArrayList<>();
        for (Task task:agent.tasks()) {
            if (!task.active() || (task.clock() && (mode!=null || person))) continue;
            if (open || person || task.goal()==goal || (goal==Goal.VISIT && !task.clock())) matches.add(task);
        }
        if (matches.isEmpty()) return reject(agent,"没有匹配的进行中任务。请先查看等候列表，或新建要留意的事。");
        return new TaskFollowUp(agent,matches,delta,direction,mode,matches.size()>1 ?
                "要调整哪一项？请点选，其他任务保持原样。" : "请核对等候对象和这次调整。");
    }

    public boolean needsTime() { return direction!=0; }

    public String describe() {
        if (selectedMode!=null) return HomeAgent.policy(selectedMode);
        if (needsTime()) return "还需要你选择"+(direction>0 ? "延长" : "缩短")+"几分钟";
        return "从原结束时间"+(deltaMinutes>0?"延长 ":"缩短 ")+Math.abs(deltaMinutes)+" 分钟";
    }

    /** Validate against the same live task identity, not a later task of the same category. */
    public Adjustment preview(HomeAgent agent,Task target,long now) {
        return preview(agent,target,now,0);
    }

    /** An answer is required exactly when the original request lacked a precise duration. */
    public Adjustment preview(HomeAgent agent,Task target,long now,int answerMinutes) {
        if (needsTime() ? (answerMinutes<=0 || answerMinutes>120) : answerMinutes!=0) return null;
        if (agent!=owner || !candidates.contains(target) || !agent.tick(now) ||
                agent.revision()!=revision) return null;
        return agent.adjust(target,needsTime() ? direction*answerMinutes : deltaMinutes,
                selectedMode==null ? target.mode() : selectedMode,now);
    }
}
