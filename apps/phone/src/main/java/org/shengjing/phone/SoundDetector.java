package org.shengjing.phone;

import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.shengjing.core.AcousticModel;
import org.shengjing.core.DoorbellProbe;
import org.shengjing.core.HomeSounds;
import org.shengjing.core.KnockImpacts;
import org.shengjing.core.KnockContext;
import org.shengjing.core.RingAdvisor;
import org.tensorflow.lite.Interpreter;

/** One inference per PCM window. Inference buffers are confined to the capture worker. */
final class SoundDetector implements AutoCloseable {
    static final String VISIT_HINT = "开启门铃提醒、增强识别和多窗口识别后，等候时会多留意陌生门铃。其他铃声也可能触发提醒。等候结束后恢复普通识别。";
    private final ByteBuffer original;
    private final String[] labels;
    private final int[] selected;
    private final float[][] output;
    private final byte[][][][] features = new byte[1][1][1][HomeSounds.SIZE];
    private final Map<Integer, Object> tensors = new HashMap<>();
    private final Object[] inputs = new Object[1];
    private final KnockImpacts detector = new KnockImpacts();
    private final KnockContext knocks = new KnockContext();
    private final DoorbellProbe probe;
    private final RingAdvisor rings;
    private Interpreter interpreter;
    private boolean dual;

    SoundDetector(AssetManager assets) throws IOException {
        try (AssetFileDescriptor file = assets.openFd("yamnet.tflite");
             FileInputStream stream = file.createInputStream()) {
            original = stream.getChannel().map(FileChannel.MapMode.READ_ONLY, file.getStartOffset(), file.getLength());
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                assets.open("yamnet_label_list.txt"), StandardCharsets.UTF_8))) {
            labels = reader.lines().toArray(String[]::new);
        }
        probe = new DoorbellProbe(labels);
        rings = RingAdvisor.room(labels);
        String[] names = {"Knock", "Doorbell", "Alarm clock", "Door", "Wood", "Ding-dong"};
        selected = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            selected[i] = Arrays.asList(labels).indexOf(names[i]);
            if (selected[i] < 0) throw new IllegalArgumentException("Missing target label");
        }
        output = new float[1][labels.length];
        tensors.put(0, output);
        tensors.put(1, features);
        try {
            interpreter = open(AcousticModel.exposeEmbedding(original.duplicate()));
            dual = Arrays.equals(interpreter.getOutputTensor(1).shape(), new int[]{1, 1, 1, HomeSounds.SIZE})
                    && interpreter.getOutputTensor(1).dataType() == org.tensorflow.lite.DataType.INT8
                    && interpreter.getOutputTensor(1).quantizationParams().getZeroPoint() == -128;
        } catch (RuntimeException unsupported) {
            dual = false;
        }
        if (!dual) fallback();
    }

    private Interpreter open(ByteBuffer graph) {
        Interpreter model = new Interpreter(graph, new Interpreter.Options().setNumThreads(2));
        if (!Arrays.equals(model.getInputTensor(0).shape(), new int[]{15600})
                || !Arrays.equals(model.getOutputTensor(0).shape(), new int[]{1, labels.length})) {
            model.close();
            throw new IllegalArgumentException("Model shape mismatch");
        }
        return model;
    }

    private void fallback() {
        close();
        dual = false;
        interpreter = open(original);
    }

    static final class Result {
        final float[] raw = new float[6];
        Skip skip = Skip.NONE;
        boolean featuresReady;
        float[] embedding;
        AcousticModel.Projection projection;
        boolean pair;
        boolean suppressKnock;
        long visitCandidate = -1;
        int[] pitches;
        String topLabel;
        float topScore = -1;
        byte probe;
        RingAdvisor.Advice ring = RingAdvisor.Advice.NONE;
    }

    void restartEvidence() {
        rings.reset();
        knocks.reset();
    }

    enum Skip { NONE, PAUSED, ZERO }

    static Skip skip(double dbfs, boolean quiet, boolean lesson, boolean probe) {
        if (dbfs == Double.NEGATIVE_INFINITY) return Skip.ZERO;
        return quiet && !lesson && !probe ? Skip.PAUSED : Skip.NONE;
    }

    Result heartbeat(Skip skip) {
        Result result = new Result();
        result.skip = skip;
        result.featuresReady = dual;
        return result;
    }

    Result infer(float[] samples, boolean collectProbe, long at, boolean analyzeTemporal, long focus) {
        Result frame = new Result();
        if (dual) {
            try {
                inputs[0] = samples;
                interpreter.runForMultipleInputsOutputs(inputs, tensors);
                frame.embedding = new float[HomeSounds.SIZE];
                for (int i = 0; i < HomeSounds.SIZE; i++) frame.embedding[i] = features[0][0][0][i] + 128;
            } catch (RuntimeException unsupported) {
                fallback();
            }
        }
        if (!dual) interpreter.run(samples, output);
        for (int i = 0; i < selected.length; i++) frame.raw[i] = output[0][selected[i]];
        if (analyzeTemporal && dual) frame.projection = AcousticModel.project(frame.embedding);
        double support = frame.projection != null && frame.raw[0] > 0 ? frame.projection.knock : 0;
        frame.pair = detector.matchesVerified(samples, frame.raw, support,
                frame.projection == null ? null : frame.embedding);
        for (int i = 0; i < labels.length; i++) {
            float value = output[0][i];
            if (value >= 0 && value <= 1 && value > frame.topScore) {
                frame.topLabel = labels[i];
                frame.topScore = value;
            }
        }
        if (analyzeTemporal && dual) {
            RingAdvisor.Advice observed = rings.observeProjected(samples, output[0], frame.projection, at);
            boolean knock = frame.pair || frame.raw[0] != 0;
            frame.ring = rings.refine(rings.recoverResidence(rings.review(observed), knock), knock);
            if (rings.focusReady(focus) && frame.ring == RingAdvisor.Advice.NONE &&
                    rings.refineVisit(rings.supplementVisit(frame.ring, knock), knock) == RingAdvisor.Advice.ROOM_BELL) {
                frame.visitCandidate = focus;
            }
            frame.suppressKnock = knocks.suppress(samples, frame.embedding, frame.raw[0],
                    frame.projection.knock, frame.pair, at);
            frame.pair = rings.reviewPair(knocks, frame.pair, frame.suppressKnock, frame.raw,
                    frame.projection.knock, at, focus,
                    frame.ring != RingAdvisor.Advice.NONE || frame.visitCandidate >= 0);
            RingAdvisor.Choice choice = rings.choose(frame.ring, frame.raw, frame.projection.knock,
                    frame.pair && !frame.suppressKnock, at, focus, output[0], samples);
            if (choice == RingAdvisor.Choice.REJECT_PAIR) frame.pair = false;
            if (choice == RingAdvisor.Choice.BELL) frame.ring = RingAdvisor.Advice.ROOM_BELL;
            if (choice == RingAdvisor.Choice.CLOCK && frame.visitCandidate < 0)
                frame.ring = RingAdvisor.Advice.ROOM_CLOCK;
            if (choice == RingAdvisor.Choice.VISIT) frame.visitCandidate = focus;
            frame.pitches = rings.pitches();
        } else restartEvidence();
        if (collectProbe) frame.probe = probe.compare(output[0]);
        return frame;
    }

    @Override public void close() {
        if (interpreter != null) interpreter.close();
        interpreter = null;
    }
}
