package org.shengjing.phone;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import org.shengjing.phone.TouchSignals.Signal;

/** A single shuffled pass, optionally followed by a fresh pass over mistakes only. */
final class RhythmDrill {
    private final List<Signal> questions;
    private final EnumSet<Signal> missed=EnumSet.noneOf(Signal.class);
    private int answered;
    RhythmDrill(EnumSet<Signal> questions) {
        this.questions=new ArrayList<>(questions);
        Collections.shuffle(this.questions);
    }
    int total(){return questions.size();}
    int answered(){return answered;}
    boolean finished(){return answered==total();}
    Signal current(){return questions.get(answered);}
    boolean answer(Signal choice){
        Signal actual=current();
        answered++;
        if(choice==actual)return true;
        missed.add(actual);
        return false;
    }
    int correct(){return answered-missed.size();}
    EnumSet<Signal> missed(){return missed.clone();}
}
