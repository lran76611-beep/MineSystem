package com.minesystem.voice;

import com.minesystem.AisysMod;
import com.minesystem.agent.AgentLoop;
import com.minesystem.chat.ChatStore;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

/**
 * The push-to-talk voice loop: record, transcribe, hand the text to the agent,
 * and speak the reply.
 *
 * <p>Each stage runs off the render thread (recording and HTTP both block), and
 * status is reported through the player's action bar rather than chat so it does
 * not spam the transcript.
 */
@OnlyIn(Dist.CLIENT)
public final class VoiceController {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final MicRecorder recorder = new MicRecorder();
    private final AsrClient asr = new AsrClient();
    private final TtsClient tts = new TtsClient();
    private final VoicePlayback playback = new VoicePlayback();
    /** Replies are spoken sentence by sentence through this shared queue. */
    private final ReplySpeech replySpeech = new ReplySpeech(this::synthesizeSentence,
            new ReplySpeech.Player() {
                @Override
                public void play(byte[] audio) {
                    VoiceSettings settings = AisysMod.getVoiceSettings();
                    String error = playback.play(audio, settings == null ? 1.0f : (float) settings.tts.volume);
                    if (error != null && !error.isBlank()) throw new IllegalStateException(error);
                }

                @Override
                public boolean isPlaying() {
                    return playback.isPlaying();
                }

                @Override
                public void stopPlayback() {
                    playback.stop();
                }

                @Override
                public void awaitEnd(long timeoutMs) {
                    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(
                            Math.max(0L, timeoutMs));
                    // Wait in short slices: formats on the conversion path have no STOP latch,
                    // so a single full-timeout await would stall the reply queue for minutes.
                    while (playback.isPlaying()) {
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0L) return;
                        playback.awaitEnd(Math.max(1L, Math.min(10L,
                                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remaining))));
                        if (Thread.currentThread().isInterrupted()) return;
                        // The conversion path has no latch to block in awaitEnd; bound its polling rate.
                        if (playback.isPlaying()) {
                            try {
                                Thread.sleep(5L);
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                return;
                            }
                        }
                    }
                }
            },
            new ReplySpeech.SentenceListener() {
                @Override
                public void onSentence(String text) {
                    com.minesystem.avatar.HudAvatar hud = AisysMod.getHudAvatar();
                    if (hud != null) hud.onSpeechSentence(text);
                }

                @Override
                public void onSpeechEnd(boolean spokeAudio) {
                    com.minesystem.avatar.HudAvatar hud = AisysMod.getHudAvatar();
                    if (hud != null) hud.onSpeechEnd(spokeAudio);
                }

                @Override
                public void onSpeechFailure(String error) {
                    status("朗读暂不可用，本次回复已保留为文字。");
                }
            });

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "Aisys-Voice");
        thread.setDaemon(true);
        return thread;
    });

    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile boolean listening;

    /** True while the whole loop is running. */
    public boolean isBusy() {
        return busy.get();
    }

    public boolean isRecording() {
        return recorder.isRecording();
    }

    /** True while the VAD is inside a spoken segment (always-on mode). */
    public boolean isCapturingSpeech() {
        return recorder.isCapturingSpeech();
    }

    /** True while the always-on microphone is open. */
    public boolean isListening() {
        return listening;
    }

    /** Begins an explicit, microphone-only input level test. */
    public boolean startMicLevelTest(IntConsumer listener) {
        return recorder.startLevelMeter(listener);
    }

    /** True while the level meter still owns the capture request. */
    public boolean isMicLevelTesting() {
        return recorder.isMetering();
    }

    /** Stops the explicit meter and releases its capture line. */
    public void stopMicLevelTest() {
        recorder.stopLevelMeter();
    }

    /**
     * Records a short test clip and transcribes it through the supplied ASR configuration
     * without forwarding the result to the companion agent. Must be called off the render thread.
     */
    public AsrClient.Result testAsrOnce(String baseUrl, String apiKey, String model,
                                        String language, int seconds) {
        if (!busy.compareAndSet(false, true)) {
            return AsrClient.Result.failure("voice loop is busy");
        }
        boolean wasListening = listening;
        if (wasListening) recorder.stopListening();
        try {
            byte[] wav = recorder.record(clamp(seconds, 2, 6));
            if (wav == null || wav.length == 0) {
                return AsrClient.Result.failure("microphone unavailable");
            }
            return asr.transcribe(baseUrl, apiKey, model, language, wav);
        } finally {
            busy.set(false);
            if (wasListening) applyListenMode();
        }
    }

    public VoicePlayback playback() {
        return playback;
    }

    /** Starts a recording, or ends the current one when already recording. */
    public void togglePushToTalk() {
        if (recorder.isRecording()) {
            recorder.stop();
            return;
        }
        if (busy.get()) {
            status("minesystem.voice.busy");
            return;
        }
        VoiceSettings settings = AisysMod.getVoiceSettings();
        if (settings == null || !settings.voiceEnabled) {
            status("minesystem.voice.disabled");
            return;
        }
        int seconds = Math.max(2, Math.min(120, settings.listen.micSeconds));
        // One capture line at a time: the listener pauses while the key is held.
        boolean wasListening = listening;
        if (wasListening) recorder.stopListening();
        busy.set(true);
        worker.submit(() -> {
            try {
                runLoop(seconds, settings);
            } finally {
                busy.set(false);
                if (wasListening) applyListenMode();
            }
        });
    }

    private void runLoop(int seconds, VoiceSettings settings) {
        try {
            status("minesystem.voice.recording");

            byte[] wav = recorder.record(seconds);
            if (wav == null) {
                status("minesystem.voice.noMic");
                return;
            }
            if (!settings.voiceEnabled) return;
            transcribeAndReply(wav, settings);
        } finally {
            busy.set(false);
        }
    }

    /** ASR -> agent -> speech, the shared body of push-to-talk and always-on segments. */
    private void transcribeAndReply(byte[] wav, VoiceSettings settings) {
        status("minesystem.voice.transcribing");
        AsrClient.Result transcript = asr.transcribe(
                settings.asr.baseUrl,
                settings.asr.apiKey,
                settings.asr.model,
                settings.asr.language,
                wav);

        if (!transcript.ok()) {
            LOGGER.warn("[minesystem] transcription failed: {}", transcript.error());
            status("minesystem.voice.asrFailed", transcript.error());
            return;
        }
        String text = transcript.text();
        if (text.isBlank()) {
            status("minesystem.voice.heardNothing");
            return;
        }

        // Echo what was heard so the player can confirm the transcript.
        status("minesystem.voice.heard", text);
        LOGGER.info("[minesystem] voice input: {}", text);

        AgentLoop loop = AisysMod.getAgentLoop();
        if (loop == null) {
            status("minesystem.voice.noAgent");
            return;
        }
        sendAndSpeak(loop, text);
    }

    /**
     * Syncs the always-on listener with the stored settings: open when both the
     * voice loop and the always-on switch are on, closed otherwise. Called
     * after every place the relevant settings change (save, tab leave, close,
     * the /minesystem voice on|off commands).
     */
    public void applyListenMode() {
        VoiceSettings settings = AisysMod.getVoiceSettings();
        boolean want = settings != null && settings.voiceEnabled && settings.listen.alwaysOn;
        if (want && !listening) {
            startListening(settings);
        } else if (!want && listening) {
            stopListening();
        }
    }

    private void startListening(VoiceSettings settings) {
        VoiceSettings.Listen p = settings.listen;
        MicRecorder.ListenParams params = new MicRecorder.ListenParams(
                clamp(p.silenceMs, 200, 5000),
                clamp(p.minSpeechMs, 100, 3000),
                Math.max(0, p.energyThreshold),
                clamp(p.preRollMs, 0, 2000),
                clamp(p.micSeconds, 2, 120));
        // Closed for the whole reply - audible or between sentences - so the
        // companion never transcribes its own voice and a player cannot stack a
        // second turn onto a reply that is still being spoken.
        recorder.startListening(params, () -> !isReplying(), wav -> {
            if (busy.get()) {
                status("minesystem.voice.busy");
                return;
            }
            VoiceSettings current = AisysMod.getVoiceSettings();
            if (current == null || !current.voiceEnabled) return;
            busy.set(true);
            worker.submit(() -> {
                try {
                    transcribeAndReply(wav, current);
                } finally {
                    busy.set(false);
                }
            });
        });
        if (recorder.isListening()) {
            listening = true;
            status("minesystem.voice.listening");
        }
    }

    private void stopListening() {
        recorder.stopListening();
        listening = false;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private void sendAndSpeak(AgentLoop loop, String text) {
        // The reply goes through the same speech gate as a typed conversation:
        // sentences are spoken as they stream, with the display gated to match.
        // The display itself is the transcript/HUD, so this side stays empty.
        loop.sendUserMessage(text, gateReply(new AgentLoop.AgentCallback() {
            @Override public void onChunk(String delta) {
            }

            @Override public void onComplete(String fullText) {
            }

            @Override public void onError(String error) {
                status("minesystem.voice.replyFailed", error);
            }
        }));
    }

    /**
     * Plays a local audio file, for testing playback without the rest of the voice loop.
     *
     * <p>The loop is record -> transcribe -> reply -> speak, so a fault anywhere in it
     * looks exactly like a fault in playback. This is the way to reach the last step
     * alone, and it needs no endpoint, key or microphone: it also exercises whichever
     * decoder the file needs, so an mp3 here proves the jlayer path rather than the JDK's
     * WAV reader.
     *
     * <p>Runs on the calling thread. Decoding a few seconds of audio and opening the line
     * takes a moment, which is acceptable for a command a player types deliberately, and
     * it means the result can be reported back in chat rather than only to the log.
     *
     * @return an empty string on success, or a human-readable reason it failed
     */
    public String playFile(File file, float volume) {
        if (file == null || !file.isFile()) return "no such file: " + file;
        try {
            byte[] audio = java.nio.file.Files.readAllBytes(file.toPath());
            String error = playback.play(audio, volume);
            if (!error.isEmpty()) LOGGER.warn("[minesystem] playFile {}: {}", file, error);
            return error;
        } catch (Exception e) {
            LOGGER.warn("[minesystem] cannot read {}: {}", file, e.toString());
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private volatile long replyBindingGeneration;
    private final java.util.concurrent.atomic.AtomicLong hudReplyIds = new java.util.concurrent.atomic.AtomicLong();

    /** Invalidates reply-bound HUD/audio callbacks when a persona or HUD binding is replaced. */
    public void invalidateHudReplies() {
        replyBindingGeneration++;
        replySpeech.cancelReplies();
    }

    /** A store replacement invalidates even callbacks queued before an A/B/A switch. */
    public void onChatStoreChanged() {
        invalidateHudReplies();
    }

    /** Wraps text callbacks with conversation-scoped asynchronous speech. */
    /** Wraps streamed text for the HUD and, when enabled, binds TTS to this reply's id. */
    public AgentLoop.AgentCallback gateReply(AgentLoop.AgentCallback downstream) {
        return gateReply(downstream, false);
    }

    /**
     * Wraps streamed text for the HUD; when {@code mustFinish} is true (such as the first-meeting
     * self-introduction), the HUD subtitle timeline protects this reply from screen-pause backlog drops.
     */
    public AgentLoop.AgentCallback gateReply(AgentLoop.AgentCallback downstream, boolean mustFinish) {
        VoiceSettings settings = AisysMod.getVoiceSettings();
        boolean ttsDriven = settings != null && settings.tts.enabled;
        ChatStore replyStore = AisysMod.getChatStore();
        var replyHud = AisysMod.getHudAvatar();
        var previousReply = replyStore == null ? null : replyStore.latestSpokenReply();
        long generation = replyBindingGeneration;
        long replyId = hudReplyIds.incrementAndGet();
        java.util.function.BooleanSupplier isCurrent = () -> generation == replyBindingGeneration
                && AisysMod.getChatStore() == replyStore && AisysMod.getHudAvatar() == replyHud;

        AgentLoop.AgentCallback streamed = new AgentLoop.AgentCallback() {
            private boolean begun;

            private void begin() {
                if (begun) return;
                begun = true;
                if (isCurrent.getAsBoolean() && replyHud != null)
                    replyHud.onReplyBegin(replyId, ttsDriven, mustFinish);
            }

            @Override public void onChunk(String delta) {
                begin();
                if (isCurrent.getAsBoolean() && replyHud != null)
                    replyHud.onReplyChunk(replyId, delta, ttsDriven, mustFinish);
                downstream.onChunk(delta);
            }

            // The subtitle reads the newline in the stream as the end of a sentence.
            @Override public void onLineBreak(String expression) {
                downstream.onLineBreak(expression);
            }

            // A line is shown the moment it is said, while she may still be working.
            @Override public void onLineEnd(String line) {
                if (isCurrent.getAsBoolean() && replyHud != null) replyHud.onReplyLineEnd(replyId, line, ttsDriven);
                downstream.onLineEnd(line);
            }

            @Override public void onComplete(String fullText) {
                begin();
                if (isCurrent.getAsBoolean() && replyHud != null)
                    replyHud.onReplyEnd(replyId, fullText, ttsDriven, mustFinish);
                downstream.onComplete(fullText);
            }

            @Override public void onTruncated(String partial) {
                begin();
                if (isCurrent.getAsBoolean() && replyHud != null)
                    replyHud.onReplyEnd(replyId, partial, ttsDriven, mustFinish);
                downstream.onTruncated(partial);
            }

            @Override public void onCancelled(String partial) {
                if (isCurrent.getAsBoolean() && replyHud != null) replyHud.onReplyCancelled(replyId);
                downstream.onCancelled(partial);
            }

            @Override public void onError(String error) {
                if (isCurrent.getAsBoolean() && replyHud != null) replyHud.onReplyCancelled(replyId);
                downstream.onError(error);
            }
        };
        if (!ttsDriven) return streamed;

        return replySpeech.gate(streamed, new ReplySpeech.SentenceListener() {
            private volatile com.google.gson.JsonObject receipt;

            @Override public void onTextEnd(String text) {
                if (replyStore == null) return;
                var latest = replyStore.latestSpokenReply();
                if (latest != previousReply) receipt = latest;
            }

            @Override public void onSentence(String text) {
                Minecraft.getInstance().execute(() -> {
                    if (isCurrent.getAsBoolean() && replyHud != null)
                        replyHud.onReplySpeechSentence(replyId, text);
                });
            }

            @Override public void onSentenceEnd(String text) {
                Minecraft.getInstance().execute(() -> {
                    if (isCurrent.getAsBoolean() && replyHud != null)
                        replyHud.onReplySpeechSentenceEnd(replyId, text);
                });
            }

            @Override public void onSpeechEnd(boolean spokeAudio) {
                Minecraft.getInstance().execute(() -> {
                    if (!isCurrent.getAsBoolean()) return;
                    if (spokeAudio && replyStore != null) replyStore.markReplyRead(receipt);
                    if (replyHud != null) replyHud.onReplySpeechEnd(replyId, spokeAudio);
                });
            }

            @Override public void onSpeechFailure(String error) {
                Minecraft.getInstance().execute(() -> {
                    if (!isCurrent.getAsBoolean()) return;
                    if (replyHud != null) replyHud.onReplySpeechFailure(replyId);
                    status("朗读暂不可用，本次回复已保留为文字。");
                });
            }
        });
    }

    /** Manual HUD actions target the active sentence without a second playback path. */
    public boolean skipCurrentReplySentence() {
        return replySpeech.skipCurrentSentence();
    }

    /** Combat/alert hooks hold ordinary voice too; no detector is inferred here. */
    public void holdReplySpeech(boolean value) {
        replySpeech.setHeld(value);
    }

    /** True while a reply is held for or spoken as voice; display text still streams. */
    public boolean isReplySpeechHolding() {
        VoiceSettings settings = AisysMod.getVoiceSettings();
        return settings != null && settings.tts.enabled && replySpeech.isHolding();
    }

    /** True while reply audio is actually sounding. */
    public boolean isSpeakingPlayback() {
        return playback.isPlaying();
    }

    /**
     * True from the moment a reply starts arriving until its last sentence has
     * been spoken - including the synthesis gaps between sentences. The
     * microphone is closed for this whole stretch: the gaps are seconds long,
     * and a player who spoke into one would start a second turn on top of a
     * reply that is still being read out.
     */
    public boolean isReplying() {
        return isReplySpeechHolding() || playback.isPlaying();
    }

    private TtsClient.Result synthesizeSentence(String text) {
        VoiceSettings settings = AisysMod.getVoiceSettings();
        TtsAdapter adapter = settings == null || AisysMod.getTtsAdapters() == null ? null
                : AisysMod.getTtsAdapters().find(settings.tts.adapterId);
        return tts.synthesize(adapter, settings.tts, text);
    }

    /** Speaks text if speech output is enabled; safe to call from any thread. */
    public void speak(String text) {
        if (text == null || text.isBlank()) return;
        VoiceSettings settings = AisysMod.getVoiceSettings();
        if (settings == null || !settings.tts.enabled) return;
        TtsAdapter adapter = AisysMod.getTtsAdapters() == null
                ? null : AisysMod.getTtsAdapters().find(settings.tts.adapterId);

        worker.submit(() -> {
            TtsClient.Result result = tts.synthesize(adapter, settings.tts, text);
            if (!result.ok()) {
                LOGGER.warn("[minesystem] speech synthesis failed: {}", result.error());
                return;
            }
            String error = playback.play(result.audio(), (float) settings.tts.volume);
            if (!error.isEmpty()) LOGGER.warn("[minesystem] playback: {}", error);
        });
    }

    /**
     * Plays raw audio bytes and reports the failure, for the audio page's test
     * button — it speaks regardless of the enabled flag because pressing it is
     * the explicit intent.
     *
     * @return an empty string on success, or a human-readable reason
     */
    public String playBytes(byte[] audio, float volume) {
        if (audio == null || audio.length == 0) return "no audio";
        return playback.play(audio, volume);
    }

    /** Mirrors replies spoken outside the voice loop when TTS is on. */
    public void attachTo(ChatStore chatStore) {
        if (chatStore == null) return;
        // The HUD already listens; speech is triggered from the voice loop so a
        // text chat answer is not read aloud unexpectedly.
    }

    public void shutdown() {
        replySpeech.shutdown();
        recorder.stopLevelMeter();
        recorder.stopListening();
        recorder.stop();
        playback.stop();
        worker.shutdownNow();
    }

    // ---- status reporting --------------------------------------------------

    private static void status(String key, Object... args) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return;
        minecraft.execute(() -> {
            if (minecraft.player == null) {
                LOGGER.info("[minesystem] voice status: {}", Component.translatable(key, args).getString());
                return;
            }
            minecraft.player.displayClientMessage(
                    Component.translatable(key, args), true);
        });
    }
}
