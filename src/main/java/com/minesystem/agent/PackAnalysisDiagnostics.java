package com.minesystem.agent;

import com.minesystem.goals.PackRouteTool;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.llm.ResponseDiagnostics;
import com.minesystem.llm.ToolArguments;
import com.google.gson.JsonObject;

import java.util.EnumSet;
import java.util.concurrent.atomic.AtomicLong;

/** Observational diagnostics only. No conversation, owner, token, argument or result body is retained. */
final class PackAnalysisDiagnostics {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final AtomicLong SEQUENCE = new AtomicLong();
    private enum Phase { CREATED, CONTEXT, MODEL, AFTER_MODEL, TOOL, AFTER_TOOL, COMPACTION, DISCARDED }
    private enum Event { REQUEST, RESPONSE, TOOL_START, TOOL_END, COMPACTION_START, COMPACTION_END, FAILURE, TERMINAL }
    private enum Action { NONE, READ, BEGIN, INSPECT, WRITE_CHAPTER, WRITE_OVERVIEW, FINISH, SAVE, SELECT, OTHER_ROUTE_ACTION, UNREADABLE_ROUTE_ACTION,
        QUERY_GOALS, QUERY_QUESTS, FIND_RECIPES, ITEM_INFO, LIST_ITEMS, LIST_INVENTORY, PACK_INFO, OTHER_TOOL }
    private enum Failure { NONE, TIMEOUT, IO, INVALID_RESPONSE, OTHER }

    private final long id = SEQUENCE.incrementAndGet();
    private int round;
    private String protocol = "unreported";
    private int configuredOutput = -1, contextWindow = -1;
    private Phase phase = Phase.CREATED;
    private Action lastAction = Action.NONE;
    private String requestedActions = "[]";
    private ResponseDiagnostics response = ResponseDiagnostics.UNKNOWN;
    private Failure failure = Failure.NONE;
    private PackRouteTool.DiagnosticProgress progress = unavailable();
    private boolean terminalLogged;

    void beginRound(int next, ProviderSpec spec) {
        round = next;
        protocol = spec.dialect().id();
        configuredOutput = spec.maxTokens() > 0 ? spec.maxTokens() : -1;
        contextWindow = spec.contextLength() > 0 ? spec.contextLength() : -1;
        phase = Phase.CONTEXT;
        response = ResponseDiagnostics.UNKNOWN;
        requestedActions = "[]";
        failure = Failure.NONE;
    }

    void progress(PackRouteTool.DiagnosticProgress value) {
        if (value != null) progress = value;
    }

    void request(int messages, int tools, PackRouteTool.DiagnosticProgress value) {
        progress(value);
        phase = Phase.MODEL;
        event(Event.REQUEST, "messages=" + messages + " tools=" + tools
                + " configured_output_tokens=" + count(configuredOutput) + " configured_context_window=" + count(contextWindow));
    }

    void response(LlmClient.ChatResult value) {
        response = value.diagnostics();
        EnumSet<Action> actions = EnumSet.noneOf(Action.class);
        if (value.toolCalls() != null) for (LlmClient.ToolCall call : value.toolCalls()) {
            if (call == null) continue;
            actions.add(action(call.name(), ToolArguments.first(call.arguments())));
        }
        requestedActions = actions.toString();
        phase = Phase.AFTER_MODEL;
        event(Event.RESPONSE, accounting(response) + " incomplete=" + value.truncated()
                + " text_chars=" + (value.content() == null ? 0 : value.content().length())
                + " tool_calls=" + (value.toolCalls() == null ? 0 : value.toolCalls().size())
                + " requested_actions=" + requestedActions);
    }

    void toolStart(String name, JsonObject args) {
        lastAction = action(name, args);
        phase = Phase.TOOL;
        event(Event.TOOL_START, "action=" + lastAction);
    }

    void toolEnd(int resultChars, PackRouteTool.DiagnosticProgress value) {
        progress(value);
        phase = Phase.AFTER_TOOL;
        event(Event.TOOL_END, "action=" + lastAction + " result_chars=" + resultChars);
    }

    void compactionStart() {
        phase = Phase.COMPACTION;
        event(Event.COMPACTION_START, "");
    }

    void compactionEnd(LlmClient.ChatResult result, boolean recorded) {
        event(Event.COMPACTION_END, "recorded=" + recorded + " "
                + accounting(result == null ? ResponseDiagnostics.UNKNOWN : result.diagnostics())
                + " incomplete=" + (result != null && result.truncated()));
        phase = Phase.CONTEXT;
    }

    void compactionFailure(Throwable error) {
        event(Event.COMPACTION_END, "recorded=false failure=" + classify(error) + " "
                + accounting(error instanceof LlmClient.ResponseException failed ? failed.diagnostics() : ResponseDiagnostics.UNKNOWN));
        phase = Phase.CONTEXT;
    }

    void failure(Throwable error) {
        failure = classify(error);
        if (error instanceof LlmClient.ResponseException failed) response = failed.diagnostics();
        event(Event.FAILURE, "failure=" + failure + " " + errorSignature(error));
    }

    private static final int MAX_ERROR_MESSAGE_CHARS = 16_384;
    private static final int MAX_ERROR_BODY_CHARS = 8_192;
    private static final java.util.regex.Pattern HTTP_STATUS =
            java.util.regex.Pattern.compile("^HTTP ([1-5][0-9]{2}) from LLM \\(");
    private static final java.util.regex.Pattern ERROR_TOKEN =
            java.util.regex.Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,47}$");

    /** Fixed-shape diagnosis only; neither exception prose, URLs nor arbitrary body fields are returned. */
    static String errorSignature(Throwable error) {
        if (error == null) return "error=none";
        StringBuilder out = new StringBuilder("error=").append(error.getClass().getSimpleName());
        Throwable cause = error.getCause();
        if (cause != null && cause != error) out.append(" cause=").append(cause.getClass().getSimpleName());
        String message = error.getMessage();
        if (message == null) return out.toString();
        java.util.regex.Matcher status = HTTP_STATUS.matcher(message);
        if (!status.find()) return out.toString();
        out.append(" http=").append(status.group(1));
        if (message.length() > MAX_ERROR_MESSAGE_CHARS) return out.toString();
        int marker = message.indexOf("): ", status.end());
        if (marker < 0 || marker > 4096) return out.toString();
        String body = message.substring(marker + 3).strip();
        if (body.length() > MAX_ERROR_BODY_CHARS || !body.startsWith("{") || !body.endsWith("}")) return out.toString();
        try (var reader = new com.google.gson.stream.JsonReader(new java.io.StringReader(body))) {
            reader.setLenient(false);
            JsonObject parsed = new com.google.gson.Gson().getAdapter(JsonObject.class).read(reader);
            if (reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT || parsed == null) return out.toString();
            com.google.gson.JsonElement rawError = parsed.get("error");
            if (rawError == null || !rawError.isJsonObject()) return out.toString();
            JsonObject fields = rawError.getAsJsonObject();
            for (String name : java.util.List.of("type", "code")) {
                com.google.gson.JsonElement value = fields.get(name);
                if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) continue;
                String token = value.getAsString();
                if (ERROR_TOKEN.matcher(token).matches()) out.append(' ').append(name).append('=').append(token);
            }
        } catch (java.io.IOException | RuntimeException malformedBody) {
            // Malformed or oversized provider bodies are deliberately omitted from diagnostics.
        }
        return out.toString();
    }

    void finish(AgentLoop.TurnStatus status) {
        if (terminalLogged) return;
        terminalLogged = true;
        event(Event.TERMINAL, "status=" + (status == null ? AgentLoop.TurnStatus.ERROR : status)
                + " last_action=" + lastAction + " requested_actions=" + requestedActions
                + " failure=" + failure + " " + accounting(response));
    }

    void clear() {
        round = 0;
        protocol = "unreported";
        configuredOutput = contextWindow = -1;
        phase = Phase.DISCARDED;
        lastAction = Action.NONE;
        requestedActions = "[]";
        response = ResponseDiagnostics.UNKNOWN;
        failure = Failure.NONE;
        progress = unavailable();
    }

    private void event(Event event, String facts) {
        LOGGER.info("[minesystem] pack-analysis id={} round={} event={} phase={} protocol={} stage={} chapters={}/{} goals={}/{} saved_this_session={} {}",
                id, round, event, phase, protocol, progress.stage(), count(progress.inspectedChapters()),
                count(progress.totalChapters()), count(progress.inspectedGoals()), count(progress.totalGoals()),
                progress.savedThisSession(), facts);
    }

    private static String accounting(ResponseDiagnostics value) {
        return "stop=" + value.stopReason() + " input_tokens=" + count(value.inputTokens())
                + " output_tokens=" + count(value.outputTokens()) + " reasoning_tokens=" + count(value.reasoningTokens())
                + " requested_output_tokens=" + count(value.requestedMaxOutputTokens());
    }

    private static String count(int value) { return value < 0 ? "unknown" : Integer.toString(value); }

    private static PackRouteTool.DiagnosticProgress unavailable() {
        return new PackRouteTool.DiagnosticProgress(PackRouteTool.DiagnosticStage.UNAVAILABLE, -1, -1, -1, -1, false);
    }

    private static Failure classify(Throwable error) {
        if (error instanceof java.net.http.HttpTimeoutException || error instanceof java.util.concurrent.TimeoutException)
            return Failure.TIMEOUT;
        if (error instanceof java.io.IOException) return Failure.IO;
        if (error instanceof IllegalArgumentException || error instanceof com.google.gson.JsonParseException)
            return Failure.INVALID_RESPONSE;
        return Failure.OTHER;
    }

    private static Action action(String name, JsonObject args) {
        if (name == null) return Action.OTHER_TOOL;
        if (!"pack_route".equals(name)) return switch (name) {
            case "query_goals" -> Action.QUERY_GOALS;
            case "query_quests" -> Action.QUERY_QUESTS;
            case "find_recipes" -> Action.FIND_RECIPES;
            case "item_info" -> Action.ITEM_INFO;
            case "list_items" -> Action.LIST_ITEMS;
            case "list_inventory" -> Action.LIST_INVENTORY;
            case "pack_info" -> Action.PACK_INFO;
            default -> Action.OTHER_TOOL;
        };
        if (args == null) return Action.UNREADABLE_ROUTE_ACTION;
        if (!args.has("action")) return Action.READ;
        var raw = args.get("action");
        if (!raw.isJsonPrimitive() || !raw.getAsJsonPrimitive().isString()) return Action.UNREADABLE_ROUTE_ACTION;
        return switch (raw.getAsString().trim()) {
            case "read" -> Action.READ;
            case "begin" -> Action.BEGIN;
            case "inspect" -> Action.INSPECT;
            case "write_chapter" -> Action.WRITE_CHAPTER;
            case "write_overview" -> Action.WRITE_OVERVIEW;
            case "finish" -> Action.FINISH;
            case "save" -> Action.SAVE;
            case "select" -> Action.SELECT;
            default -> Action.OTHER_ROUTE_ACTION;
        };
    }
}
