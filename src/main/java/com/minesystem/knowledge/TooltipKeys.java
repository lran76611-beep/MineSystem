package com.minesystem.knowledge;

import com.google.gson.JsonElement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Bounded, pure parser for keyboard keys that can be overridden during a tooltip capture. */
public final class TooltipKeys {
    public static final int MAX_KEYS = 8;

    public enum Modifier { SHIFT, CTRL, ALT, SUPER }

    /** Immutable normalized selection, represented by keyboard names and GLFW key codes. */
    public static final class Selection {
        private final List<String> names;
        private final Set<Integer> keyCodes;
        private final boolean shift;
        private final boolean ctrl;
        private final boolean alt;
        private final boolean superKey;

        private Selection(List<String> names, Set<Integer> keyCodes) {
            this.names = List.copyOf(names);
            this.keyCodes = Collections.unmodifiableSet(new LinkedHashSet<>(keyCodes));
            this.shift = keyCodes.contains(340) || keyCodes.contains(344);
            this.ctrl = keyCodes.contains(341) || keyCodes.contains(345);
            this.alt = keyCodes.contains(342) || keyCodes.contains(346);
            this.superKey = keyCodes.contains(343) || keyCodes.contains(347);
        }

        public List<String> names() { return names; }
        public Set<Integer> keyCodes() { return keyCodes; }
        public boolean contains(int keyCode) { return keyCodes.contains(keyCode); }
        public boolean shiftDown() { return shift; }
        public boolean ctrlDown() { return ctrl; }
        public boolean altDown() { return alt; }
        public boolean superDown() { return superKey; }
        public boolean modifierDown(Modifier modifier) {
            return switch (modifier) {
                case SHIFT -> shift;
                case CTRL -> ctrl;
                case ALT -> alt;
                case SUPER -> superKey;
            };
        }
        public String displayNames() { return names.isEmpty() ? "none" : String.join(", ", names); }
    }

    private record Key(String canonical, List<Integer> codes) { }
    private static final Map<String, Key> KEYS = buildKeys();
    private static final Set<Integer> SUPPORTED_CODES;
    private static final Selection EMPTY = new Selection(List.of(), Set.of());

    static {
        LinkedHashSet<Integer> codes = new LinkedHashSet<>();
        for (Key key : KEYS.values()) codes.addAll(key.codes());
        SUPPORTED_CODES = Collections.unmodifiableSet(codes);
    }

    private TooltipKeys() { }

    /** Parse a JSON value; only an array of at most eight supported keyboard names is accepted. */
    public static Selection parse(JsonElement value) {
        if (value == null || !value.isJsonArray()) {
            throw new IllegalArgumentException("'keys' must be an array of supported keyboard key-name strings.");
        }
        if (value.getAsJsonArray().size() > MAX_KEYS) {
            throw new IllegalArgumentException("'keys' may contain at most " + MAX_KEYS + " key names.");
        }
        List<Object> names = new ArrayList<>();
        value.getAsJsonArray().forEach(element -> {
            if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                names.add(null);
            } else {
                names.add(element.getAsString());
            }
        });
        return parseNames(names);
    }

    /** Parse list values for compatibility callers and tests, rejecting non-strings identically. */
    public static Selection parseNames(List<?> values) {
        if (values == null) throw new IllegalArgumentException("'keys' must be an array, not null.");
        if (values.size() > MAX_KEYS) {
            throw new IllegalArgumentException("'keys' may contain at most " + MAX_KEYS + " key names.");
        }
        if (values.isEmpty()) return EMPTY;
        List<String> normalized = new ArrayList<>();
        LinkedHashSet<Integer> selectedCodes = new LinkedHashSet<>();
        for (int i = 0; i < values.size(); i++) {
            Object raw = values.get(i);
            if (!(raw instanceof String name)) {
                throw new IllegalArgumentException("'keys[" + i + "]' must be a supported keyboard key-name string.");
            }
            if (name.length() > 32) {
                throw new IllegalArgumentException("'keys[" + i + "]' is too long to be a supported key name.");
            }
            Key key = KEYS.get(name.toLowerCase(Locale.ROOT));
            if (key == null) {
                throw new IllegalArgumentException("'keys[" + i + "]' has unsupported keyboard key name '" + name
                        + "'. Supported modifier names are shift/ctrl/control/alt/super and left/right variants; "
                        + "letters a-z, digits 0-9, and common GLFW keyboard names are also supported. Mouse and arbitrary GLFW codes are not.");
            }
            boolean added = false;
            for (int code : key.codes()) added |= selectedCodes.add(code);
            if (added) normalized.add(key.canonical());
        }
        return new Selection(normalized, selectedCodes);
    }

    public static Selection empty() { return EMPTY; }

    /** Supported codes are exactly the finite keyboard vocabulary accepted by the parser. */
    public static boolean isSupportedKeyCode(int keyCode) { return SUPPORTED_CODES.contains(keyCode); }

    private static Map<String, Key> buildKeys() {
        Map<String, Key> keys = new LinkedHashMap<>();
        addModifier(keys, "shift", "left_shift", "right_shift", 340, 344);
        addModifier(keys, "ctrl", "left_ctrl", "right_ctrl", 341, 345);
        keys.put("control", keys.get("ctrl"));
        keys.put("left_control", keys.get("left_ctrl"));
        keys.put("right_control", keys.get("right_ctrl"));
        addModifier(keys, "alt", "left_alt", "right_alt", 342, 346);
        addModifier(keys, "super", "left_super", "right_super", 343, 347);

        for (char letter = 'a'; letter <= 'z'; letter++) add(keys, String.valueOf(letter), 65 + letter - 'a');
        for (int digit = 0; digit <= 9; digit++) add(keys, String.valueOf(digit), 48 + digit);
        add(keys, "space", 32);
        add(keys, "apostrophe", 39);
        add(keys, "comma", 44);
        add(keys, "minus", 45);
        add(keys, "period", 46);
        add(keys, "slash", 47);
        add(keys, "semicolon", 59);
        add(keys, "equal", 61);
        add(keys, "left_bracket", 91);
        add(keys, "backslash", 92);
        add(keys, "right_bracket", 93);
        add(keys, "grave_accent", 96);
        add(keys, "escape", 256);
        add(keys, "enter", 257);
        add(keys, "tab", 258);
        add(keys, "backspace", 259);
        add(keys, "insert", 260);
        add(keys, "delete", 261);
        add(keys, "right", 262);
        add(keys, "left", 263);
        add(keys, "down", 264);
        add(keys, "up", 265);
        add(keys, "page_up", 266);
        add(keys, "page_down", 267);
        add(keys, "home", 268);
        add(keys, "end", 269);
        add(keys, "caps_lock", 280);
        add(keys, "scroll_lock", 281);
        add(keys, "num_lock", 282);
        add(keys, "print_screen", 283);
        add(keys, "pause", 284);
        for (int function = 1; function <= 25; function++) add(keys, "f" + function, 289 + function);
        for (int digit = 0; digit <= 9; digit++) add(keys, "kp_" + digit, 320 + digit);
        add(keys, "kp_decimal", 330);
        add(keys, "kp_divide", 331);
        add(keys, "kp_multiply", 332);
        add(keys, "kp_subtract", 333);
        add(keys, "kp_add", 334);
        add(keys, "kp_enter", 335);
        add(keys, "kp_equal", 336);
        return Collections.unmodifiableMap(keys);
    }

    private static void addModifier(Map<String, Key> keys, String alias, String left, String right,
                                    int leftCode, int rightCode) {
        add(keys, left, leftCode);
        add(keys, right, rightCode);
        keys.put(alias, new Key(alias, List.of(leftCode, rightCode)));
    }

    private static void add(Map<String, Key> keys, String canonical, int code) {
        keys.put(canonical, new Key(canonical, List.of(code)));
    }
}
