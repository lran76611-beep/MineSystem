package com.minesystem.shop;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Reads the pack author's shop from {@code config/minesystem/shop/}.
 *
 * <pre>
 * shop/tiers.json        reward tiers, currency name, whether the agent may give items
 * shop/catalog/*.json    entries and categories, merged in file-name order
 * </pre>
 *
 * <p>Only the server reads these; clients get a snapshot. On the first run, when the folder does
 * not exist, the shipped tier table and a vanilla example catalogue are written out; an existing
 * folder is never touched again, the same rule as {@code prompts.json} and the persona presets.
 */
public final class ShopConfig {

    private static final Logger LOGGER = LogUtils.getLogger();
    static final String SEED_DIR = "/assets/minesystem/shop/";
    static final String[] SEED_FILES = {"tiers.json", "catalog/00-vanilla.json"};

    private static volatile ShopCatalog current = ShopCatalog.empty();
    /** The last tier table that read cleanly, kept when a later edit breaks the file. */
    private static ShopCatalog.Tiers lastGoodTiers;

    private ShopConfig() {
    }

    public static ShopCatalog current() {
        return current;
    }

    /** For tests and for the integrated server's shutdown: back to an empty shop. */
    public static synchronized void reset() {
        current = ShopCatalog.empty();
        lastGoodTiers = null;
    }

    /**
     * Seeds when needed, reads the folder and installs the result.
     *
     * @param itemExists whether an item id names a real item; entries naming one that does not are
     *                   skipped with a problem line
     */
    public static synchronized ShopCatalog load(File shopDir, Predicate<String> itemExists) {
        if (shopDir != null && !shopDir.exists()) seed(shopDir);
        ShopCatalog catalog = read(shopDir, itemExists, lastGoodTiers);
        if (catalog.tiers != null) lastGoodTiers = catalog.tiers;
        current = catalog;
        for (String problem : catalog.problems) LOGGER.warn("[minesystem] shop: {}", problem);
        LOGGER.info("[minesystem] shop loaded: {} tiers, {} entries", catalog.tiers.tiers.size(), catalog.entries.size());
        return catalog;
    }

    /** Pure read of a folder; nothing is installed. */
    public static ShopCatalog read(File shopDir, Predicate<String> itemExists, ShopCatalog.Tiers fallback) {
        List<String> problems = new ArrayList<>();
        ShopCatalog.Tiers tiers = null;
        File tiersFile = shopDir == null ? null : new File(shopDir, "tiers.json");
        if (tiersFile != null && tiersFile.isFile()) {
            tiers = ShopCatalog.parseTiers(readText(tiersFile, problems), "tiers.json", problems);
        } else {
            problems.add("tiers.json 不存在，使用默认档位");
        }
        if (tiers == null) tiers = fallback != null ? fallback : ShopCatalog.defaultTiers();

        Map<String, ShopCatalog.Category> categories = new LinkedHashMap<>();
        Map<String, ShopCatalog.Entry> entries = new LinkedHashMap<>();
        File catalogDir = shopDir == null ? null : new File(shopDir, "catalog");
        File[] files = catalogDir == null ? null : catalogDir.listFiles((dir, name) -> name.endsWith(".json"));
        if (files != null) {
            Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
            for (File file : files) {
                String text = readText(file, problems);
                if (text != null) ShopCatalog.mergePage(text, "catalog/" + file.getName(), categories, entries, problems);
            }
        }
        if (itemExists != null) {
            entries.values().removeIf(entry -> {
                boolean missingItem = ShopCatalog.ITEM.equals(entry.type) && !itemExists.test(entry.item);
                if (missingItem) problems.add(entry.source + "：商品 " + entry.id + "：物品不存在：" + entry.item);
                return missingItem;
            });
        }
        return new ShopCatalog(tiers, categories, entries, problems);
    }

    /** Writes the shipped files into a missing shop folder. */
    static void seed(File shopDir) {
        for (String name : SEED_FILES) {
            File target = new File(shopDir, name);
            try (InputStream in = ShopConfig.class.getResourceAsStream(SEED_DIR + name)) {
                if (in == null) continue;
                File parent = target.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) continue;
                Files.write(target.toPath(), in.readAllBytes(), java.nio.file.StandardOpenOption.CREATE_NEW);
            } catch (Exception e) {
                LOGGER.warn("[minesystem] could not seed shop file {}: {}", target, e.toString());
            }
        }
        LOGGER.info("[minesystem] seeded the example shop into {}", shopDir);
    }

    private static String readText(File file, List<String> problems) {
        try {
            String text = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            return text.startsWith("﻿") ? text.substring(1) : text;
        } catch (Exception e) {
            problems.add(file.getName() + "：无法读取（" + e + "）");
            return null;
        }
    }
}
