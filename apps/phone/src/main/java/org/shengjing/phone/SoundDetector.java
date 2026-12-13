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
import org.shengjing.core.RingAdvisor;
import org.tensorflow.lite.Interpreter;

/** One inference per PCM window. Inference buffers are confined to the capture worker. */
final class SoundDetector implements AutoCloseable {
    private final ByteBuffer original;
    private final String[] labels;
    private final int[] selected;
    private final float[][] output;
    private final byte[][][][] features = new byte[1][1][1][HomeSounds.SIZE];
    private final Map<Integer, Object> tensors = new HashMap<>();
    private final KnockImpacts detector = new KnockImpacts();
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
        float[] embedding;
        boolean pair;
        int[] pitches;
        String topLabel;
        float topScore = -1;
        byte probe;
        RingAdvisor.Advice ring = RingAdvisor.Advice.NONE;
    }

    void restartEvidence() { rings.reset(); }

    Result infer(float[] samples, boolean collectProbe, long at, boolean analyzeTemporal) {
        Result frame = new Result();
        if (dual) {
            try {
                interpreter.runForMultipleInputsOutputs(new Object[]{samples}, tensors);
                frame.embedding = new float[HomeSounds.SIZE];
                for (int i = 0; i < HomeSounds.SIZE; i++) frame.embedding[i] = features[0][0][0][i] + 128;
            } catch (RuntimeException unsupported) {
                fallback();
            }
        }
        if (!dual) interpreter.run(samples, output);
        for (int i = 0; i < selected.length; i++) frame.raw[i] = output[0][selected[i]];
        double support = analyzeTemporal && dual && frame.raw[0] > 0
                ? AcousticModel.knockConfidence(frame.embedding) : 0;
        frame.pair = detector.matches(samples, frame.raw[0], frame.raw[3], frame.raw[4], support);
        for (int i = 0; i < labels.length; i++) {
            float value = output[0][i];
            if (value >= 0 && value <= 1 && value > frame.topScore) {
                frame.topLabel = labels[i];
                frame.topScore = value;
            }
        }
        if (analyzeTemporal && dual) {
            RingAdvisor.Advice observed = rings.observe(samples, output[0], frame.embedding, at);
            frame.ring = rings.recover(rings.review(observed), frame.pair || frame.raw[0] != 0);
            frame.pitches = rings.pitches();
        } else rings.reset();
        if (collectProbe) frame.probe = probe.compare(output[0]);
        return frame;
    }

    @Override public void close() {
        if (interpreter != null) interpreter.close();
        interpreter = null;
    }
}
