package com.minesystem.agent;

import com.google.gson.JsonObject;

public interface Tool {
    String name();
    String description();
    JsonObject parametersSchema();
    String execute(JsonObject args);
}
