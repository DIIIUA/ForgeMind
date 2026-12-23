package com.forgemind.app.localai;

import com.google.ai.edge.litertlm.Backend;
import com.google.ai.edge.litertlm.Content;
import com.google.ai.edge.litertlm.Contents;
import com.google.ai.edge.litertlm.Conversation;
import com.google.ai.edge.litertlm.ConversationConfig;
import com.google.ai.edge.litertlm.Engine;
import com.google.ai.edge.litertlm.EngineConfig;
import com.google.ai.edge.litertlm.Message;
import com.google.ai.edge.litertlm.SamplerConfig;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Thin Java bridge over Google AI Edge LiteRT-LM (com.google.ai.edge.litertlm:litertlm-android).
 * Kept in Java so the Kotlin 2.2 project compiles cleanly against LiteRT-LM 0.19.x bytecode
 * without forcing a Kotlin/KSP toolchain upgrade.
 */
public final class LiteRtLmBridge {

    private static final Pattern THINK_BLOCK_PATTERN =
            Pattern.compile("(?s)<(?:think|\\|thought\\|)>.*?</(?:think|\\|thought\\|)>\\s*");
    private static final Pattern CONTROL_TOKEN_PATTERN =
            Pattern.compile("(?:<\\|im_end\\|>|<\\|endoftext\\|>|<end_of_turn>|<\\|turn\\|>)+");

    private LiteRtLmBridge() {}

    // Best-effort cleanup must not replace the original failure. Never log prompts, paths or exception messages.
    private static void noteCleanupFailure(Throwable failure) {
        try {
            android.util.Log.d("ForgeMindLocalAI", "CLEANUP_FAILED kind=" + failure.getClass().getSimpleName());
        } catch (Throwable loggingUnavailable) {
            // Diagnostics must not mask the original cleanup/init failure, including an OOM.
        }
    }

    public static final class ConversationHandle implements AutoCloseable {
        private final Conversation conversation;
        private final AtomicReference<Conversation> activeRef;

        ConversationHandle(Conversation conversation, AtomicReference<Conversation> activeRef) {
            this.conversation = conversation;
            this.activeRef = activeRef;
        }

        public String sendMessage(
                String userPrompt,
                byte[] imageBytes,
                String imageFilePath
        ) {
            List<Content> parts = new ArrayList<>(2);
            if (imageBytes != null && imageBytes.length > 0) {
                parts.add(new Content.ImageBytes(imageBytes));
            } else if (imageFilePath != null && !imageFilePath.trim().isEmpty()) {
                parts.add(new Content.ImageFile(imageFilePath.trim()));
            }
            parts.add(new Content.Text(userPrompt != null ? userPrompt : ""));

            Contents messageContents = Contents.Companion.of(parts);
            activeRef.set(conversation);
            try {
                Message reply = conversation.sendMessage(messageContents);
                return extractReplyText(reply);
            } finally {
                activeRef.compareAndSet(conversation, null);
            }
        }

        @Override
        public void close() {
            try {
                conversation.cancelProcess();
            } catch (Throwable failure) {
                noteCleanupFailure(failure);
            }
            activeRef.compareAndSet(conversation, null);
            try {
                conversation.close();
            } catch (Throwable failure) {
                noteCleanupFailure(failure);
            }
        }
    }

    public static final class EngineHandle implements AutoCloseable {
        private final Engine engine;
        private final String actualBackend;
        private final boolean visionEnabled;
        private final AtomicReference<Conversation> activeConversation = new AtomicReference<>(null);

        EngineHandle(Engine engine, String actualBackend, boolean visionEnabled) {
            this.engine = engine;
            this.actualBackend = actualBackend;
            this.visionEnabled = visionEnabled;
        }

        public String getActualBackend() {
            return actualBackend;
        }

        public boolean isVisionEnabled() {
            return visionEnabled;
        }

        public void cancelActive() {
            Conversation conv = activeConversation.get();
            if (conv != null) {
                try {
                    conv.cancelProcess();
                } catch (Throwable failure) {
                noteCleanupFailure(failure);
            }
            }
        }

        public ConversationHandle createConversation(
                String systemInstruction,
                int maxOutputTokens,
                double temperature
        ) {
            Contents sys = (systemInstruction != null && !systemInstruction.trim().isEmpty())
                    ? Contents.Companion.of(systemInstruction.trim())
                    : null;
            double clampedTemp = Math.max(0.0, Math.min(2.0, temperature));
            int clampedMaxOut = Math.max(32, Math.min(4096, maxOutputTokens));
            // Use strict greedy topK=1 when temperature <= 0.01 to eliminate hallucination/word drift
            // on compact VLMs and Russian outputs; keep tighter topK=20, topP=0.85 otherwise.
            SamplerConfig sampler = (clampedTemp <= 0.01)
                    ? new SamplerConfig(1, 1.0, 0.0, 0)
                    : new SamplerConfig(20, 0.85, clampedTemp, 0);
            Map<String, Object> extraContext = Collections.singletonMap("enable_thinking", Boolean.FALSE);
            ConversationConfig convConfig = new ConversationConfig(
                    sys,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    sampler,
                    false,
                    Collections.emptyList(),
                    extraContext,
                    null,
                    false,
                    clampedMaxOut
            );
            return new ConversationHandle(engine.createConversation(convConfig), activeConversation);
        }

        public String runPrompt(
                String systemInstruction,
                String userPrompt,
                byte[] imageBytes,
                String imageFilePath,
                int maxOutputTokens,
                double temperature
        ) {
            try (ConversationHandle conversation = createConversation(systemInstruction, maxOutputTokens, temperature)) {
                return conversation.sendMessage(userPrompt, imageBytes, imageFilePath);
            }
        }

        @Override
        public void close() {
            cancelActive();
            try {
                engine.close();
            } catch (Throwable failure) {
                noteCleanupFailure(failure);
            }
        }
    }

    public static EngineHandle openEngine(
            String modelPath,
            boolean preferGpu,
            boolean enableVision,
            int maxNumTokens,
            String cacheDir
    ) {
        return openEngine(modelPath, preferGpu, enableVision, false, maxNumTokens, cacheDir);
    }

    public static EngineHandle openEngine(
            String modelPath,
            boolean preferGpu,
            boolean enableVision,
            boolean preferCpuVision,
            int maxNumTokens,
            String cacheDir
    ) {
        int safeTokens = Math.max(512, Math.min(8192, maxNumTokens));
        Integer maxImages = enableVision ? 1 : null;

        if (preferGpu) {
            AtomicBoolean gpuOom = new AtomicBoolean(false);
            // 1. Try full GPU (text + vision) when vision encoder supports GPU delegate.
            if (!enableVision || !preferCpuVision) {
                EngineHandle fullGpu = tryInitEngine(
                        modelPath,
                        new Backend.GPU(),
                        enableVision ? new Backend.GPU() : null,
                        safeTokens,
                        maxImages,
                        cacheDir,
                        "GPU",
                        enableVision,
                        gpuOom
                );
                if (fullGpu != null) {
                    return fullGpu;
                }
            }

            // 2. Hybrid GPU text decoder + CPU vision encoder (fast decode + rock-solid vision on
            // Arm Mali GPUs and models like InternVL3.5 whose vision ops require CPU XNNPACK).
            // Skip if full GPU already hit OOM so we don't trigger a second GPU memory spike / LMKD kill.
            if (enableVision && !gpuOom.get()) {
                EngineHandle hybridGpu = tryInitEngine(
                        modelPath,
                        new Backend.GPU(),
                        new Backend.CPU(),
                        safeTokens,
                        maxImages,
                        cacheDir,
                        "GPU+CPU_VIS",
                        true,
                        gpuOom
                );
                if (hybridGpu != null) {
                    return hybridGpu;
                }
            }
        }

        // 3. Universal CPU XNNPACK fallback.
        Backend cpu = new Backend.CPU();
        Backend visionCpu = enableVision ? new Backend.CPU() : null;
        EngineConfig cpuConfig = new EngineConfig(
                modelPath,
                cpu,
                visionCpu,
                null,
                safeTokens,
                maxImages,
                cacheDir
        );
        Engine cpuEngine = new Engine(cpuConfig);
        try {
            cpuEngine.initialize();
            return new EngineHandle(cpuEngine, "CPU", enableVision);
        } catch (Throwable cpuErr) {
            try {
                cpuEngine.close();
            } catch (Throwable failure) {
                noteCleanupFailure(failure);
            }
            if (isOomOrCacheCorruption(cpuErr)) {
                clearCacheFiles(cacheDir);
            }
            throw cpuErr;
        }
    }

    private static EngineHandle tryInitEngine(
            String modelPath,
            Backend textBackend,
            Backend visionBackend,
            int safeTokens,
            Integer maxImages,
            String cacheDir,
            String label,
            boolean enableVision,
            AtomicBoolean oomFlag
    ) {
        try {
            EngineConfig config = new EngineConfig(
                    modelPath,
                    textBackend,
                    visionBackend,
                    null,
                    safeTokens,
                    maxImages,
                    cacheDir
            );
            Engine engine = new Engine(config);
            try {
                engine.initialize();
                return new EngineHandle(engine, label, enableVision);
            } catch (Throwable initErr) {
                try {
                    engine.close();
                } catch (Throwable failure) {
                noteCleanupFailure(failure);
            }
                if (isOom(initErr)) {
                    oomFlag.set(true);
                }
                if (isOomOrCacheCorruption(initErr)) {
                    clearCacheFiles(cacheDir);
                }
                return null;
            }
        } catch (Throwable outerErr) {
            if (isOom(outerErr)) {
                oomFlag.set(true);
            }
            if (isOomOrCacheCorruption(outerErr)) {
                clearCacheFiles(cacheDir);
            }
            return null;
        }
    }

    private static boolean isOom(Throwable t) {
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth++ < 8) {
            if (cur instanceof OutOfMemoryError) return true;
            String msg = cur.getMessage();
            if (msg != null) {
                String low = msg.toLowerCase(Locale.US);
                if (low.contains("out of memory") || low.contains("out_of_memory")
                        || low.contains("resource_exhausted") || low.contains("oom")) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static boolean isOomOrCacheCorruption(Throwable t) {
        if (isOom(t)) return true;
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth++ < 8) {
            String msg = cur.getMessage();
            if (msg != null) {
                String low = msg.toLowerCase(Locale.US);
                if (low.contains("data_loss") || low.contains("deserialization failed")
                        || low.contains("corrupt")) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    public static void clearCacheFiles(String cacheDir) {
        if (cacheDir == null || cacheDir.trim().isEmpty()) return;
        try {
            File dir = new File(cacheDir);
            File[] files = dir.listFiles();
            if (files == null) return;
            for (File f : files) {
                if (f != null && f.isFile()) {
                    // Remove potentially corrupted OpenCL / delegate serialized caches so next init starts clean.
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } catch (Throwable failure) {
                noteCleanupFailure(failure);
            }
    }

    private static String extractReplyText(Message reply) {
        if (reply == null) return "";
        StringBuilder sb = new StringBuilder();
        Contents contents = reply.getContents();
        if (contents != null) {
            for (Content part : contents.getContents()) {
                if (part instanceof Content.Text) {
                    sb.append(((Content.Text) part).getText());
                }
            }
        }
        String text = sb.toString().trim();
        if (text.isEmpty()) {
            String raw = reply.toString();
            text = raw != null ? raw.trim() : "";
        }
        if (text.isEmpty()) return "";
        String stripped = THINK_BLOCK_PATTERN.matcher(text).replaceAll("").trim();
        if (!stripped.isEmpty()) {
            text = stripped;
        }
        return CONTROL_TOKEN_PATTERN.matcher(text).replaceAll("").trim();
    }
}
