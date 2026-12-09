package com.minesystem.activity;

/** Restricts activity facts to ordinary conversation and existing active chat requests. */
public final class ActivityContextPolicy {
    private ActivityContextPolicy() { }

    public static boolean allowed(boolean planning, boolean analysis, boolean review) {
        return !planning && !analysis && !review;
    }
}
