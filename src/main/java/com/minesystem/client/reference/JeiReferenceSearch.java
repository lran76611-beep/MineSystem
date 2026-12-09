package com.minesystem.client.reference;

import com.minesystem.chat.reference.ChatReference;
import com.minesystem.knowledge.JeiLayoutReader;
import com.minesystem.knowledge.JeiRecipes;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Fluid;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/** JEI-optional, read-only search and exact re-resolution for ingredient references. */
public final class JeiReferenceSearch {
    private static final int MAX_QUERY_CODE_POINTS = 128;
    private static final String VARIANT_NOTICE = "";
    private static final String FALLBACK_NOTICE =
            "JEI 未安装或尚未就绪；使用注册表名称/ID 字面搜索。";
    private static final String JEI_FAILURE_NOTICE =
            "JEI 查询暂不可用；使用注册表名称/ID 字面搜索。";
    private static final String STALE_REFERENCE = "参考已失效或不再可用，请重新选择。";

    private JeiReferenceSearch() { }

    /** The shared-filter transaction is independent of optional JEI classes. */
    public interface FilterTextAccess {
        String getFilterText();
        void setFilterText(String text);
    }

    /** Restores the player's query after setting, reading, or mapping fails as well as on success. */
    public static <T, R> R withFilterText(FilterTextAccess filter, String query,
            java.util.function.Supplier<List<T>> reader,
            java.util.function.Function<List<T>, R> mapper) {
        String original = filter.getFilterText();
        try {
            filter.setFilterText(query);
            List<T> ingredients = reader.get();
            return mapper.apply(ingredients == null ? List.of() : ingredients);
        } finally {
            filter.setFilterText(original);
        }
    }


    /** Searches JEI's current filtered ingredient index, or falls back to literal registry search. */
    public static ReferenceCatalog.Page search(ChatReference.Kind kind, String query,
                                                int offset, int limit) {
        requireIngredientKind(kind);
        requireClientThread();
        String bounded = boundedQuery(query);
        int pageLimit = boundedLimit(limit);
        return searchWith(
                bounded,
                offset,
                pageLimit,
                JeiRecipes.available() && JeiRecipes.ready(),
                q -> switch (kind) {
                    case ITEM -> JeiLayoutReader.filteredItemIds(q);
                    case BLOCK -> JeiLayoutReader.filteredBlockIds(q);
                    case FLUID -> JeiLayoutReader.filteredFluidIds(q);
                    default -> throw new IllegalArgumentException("Unsupported ingredient kind");
                },
                id -> referenceForId(kind, id),
                () -> registryReferences(kind));
    }

    static ReferenceCatalog.Page searchWith(String boundedQuery, int offset, int pageLimit,
                                            boolean jeiReady,
                                            Function<String, List<String>> jeiIdLookup,
                                            Function<String, ChatReference> idResolver,
                                            Supplier<List<ChatReference>> registryReferences) {
        if (!jeiReady) {
            return ReferenceCatalog.page(registryReferences.get(), boundedQuery, offset, pageLimit,
                    "registry", FALLBACK_NOTICE);
        }

        try {
            List<String> ids = jeiIdLookup.apply(boundedQuery);
            if (ids == null) {
                return ReferenceCatalog.page(registryReferences.get(), boundedQuery, offset, pageLimit,
                        "registry", JEI_FAILURE_NOTICE);
            }
            List<ChatReference> references = new ArrayList<>(ids.size());
            for (String id : ids) {
                ChatReference reference = idResolver.apply(id);
                if (reference != null) references.add(reference);
            }
            if (references.isEmpty()) {
                ReferenceCatalog.Page fallback = ReferenceCatalog.page(
                        registryReferences.get(), boundedQuery, offset, pageLimit, "registry", FALLBACK_NOTICE);
                if (boundedQuery.isBlank() || fallback.total() > 0) {
                    return fallback;
                }
            }
            // JEI already applied the user's shared filter (including its own localized search rules).
            return ReferenceCatalog.page(references, "", offset, pageLimit, "jei", VARIANT_NOTICE);
        } catch (RuntimeException | LinkageError unavailable) {
            // An optional runtime can disappear during reload; do not report a JEI result on failure.
            return ReferenceCatalog.page(registryReferences.get(), boundedQuery, offset, pageLimit,
                    "registry", JEI_FAILURE_NOTICE);
        }
    }

    /** Re-resolves only the exact current registry entry named by a registry-scoped identity. */
    public static ChatReference resolve(ChatReference reference) {
        requireClientThread();
        if (reference == null) throw staleReference();
        return switch (reference.kind()) {
            case ITEM -> {
                Item item = resolveExact(reference, ChatReference.Kind.ITEM,
                        ForgeRegistries.ITEMS::getValue, ForgeRegistries.ITEMS::getKey);
                yield itemReference(reference.id(), item);
            }
            case BLOCK -> {
                Block block = resolveExact(reference, ChatReference.Kind.BLOCK,
                        ForgeRegistries.BLOCKS::getValue, ForgeRegistries.BLOCKS::getKey);
                yield blockReference(reference.id(), block);
            }
            case FLUID -> {
                Fluid fluid = resolveExact(reference, ChatReference.Kind.FLUID,
                        ForgeRegistries.FLUIDS::getValue, ForgeRegistries.FLUIDS::getKey);
                yield fluidReference(reference.id(), fluid);
            }
            default -> throw staleReference();
        };
    }

    private static List<ChatReference> registryReferences(ChatReference.Kind kind) {
        return switch (kind) {
            case ITEM -> itemReferences();
            case BLOCK -> blockReferences();
            case FLUID -> fluidReferences();
            default -> throw new IllegalArgumentException("Unsupported ingredient kind");
        };
    }

    private static List<ChatReference> itemReferences() {
        List<ChatReference> result = new ArrayList<>();
        for (var entry : ForgeRegistries.ITEMS.getEntries()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                result.add(itemReference(entry.getKey().location().toString(), entry.getValue()));
            }
        }
        return result;
    }

    private static List<ChatReference> blockReferences() {
        List<ChatReference> result = new ArrayList<>();
        for (var entry : ForgeRegistries.BLOCKS.getEntries()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                result.add(blockReference(entry.getKey().location().toString(), entry.getValue()));
            }
        }
        return result;
    }

    private static List<ChatReference> fluidReferences() {
        List<ChatReference> result = new ArrayList<>();
        for (var entry : ForgeRegistries.FLUIDS.getEntries()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                result.add(fluidReference(entry.getKey().location().toString(), entry.getValue()));
            }
        }
        return result;
    }

    private static ChatReference referenceForId(ChatReference.Kind kind, String rawId) {
        ResourceLocation parsed = canonicalRegistryId(rawId);
        if (parsed == null) return null;
        return switch (kind) {
            case ITEM -> {
                Item item = ForgeRegistries.ITEMS.getValue(parsed);
                yield item == null || !parsed.equals(ForgeRegistries.ITEMS.getKey(item))
                        ? null : itemReference(parsed.toString(), item);
            }
            case BLOCK -> {
                Block block = ForgeRegistries.BLOCKS.getValue(parsed);
                yield block == null || !parsed.equals(ForgeRegistries.BLOCKS.getKey(block))
                        ? null : blockReference(parsed.toString(), block);
            }
            case FLUID -> {
                Fluid fluid = ForgeRegistries.FLUIDS.getValue(parsed);
                yield fluid == null || !parsed.equals(ForgeRegistries.FLUIDS.getKey(fluid))
                        ? null : fluidReference(parsed.toString(), fluid);
            }
            default -> null;
        };
    }

    private static ChatReference itemReference(String id, Item item) {
        return reference(ChatReference.Kind.ITEM, id, Component.translatable(item.getDescriptionId()).getString());
    }

    private static ChatReference blockReference(String id, Block block) {
        return reference(ChatReference.Kind.BLOCK, id, block.getName().getString());
    }

    private static ChatReference fluidReference(String id, Fluid fluid) {
        return reference(ChatReference.Kind.FLUID, id, fluid.getFluidType().getDescription().getString());
    }

    private static ChatReference reference(ChatReference.Kind kind, String id, String localizedName) {
        String safeName = safeDisplayText(localizedName, id);
        return ChatReference.of(kind, id, "registry", safeName,
                "注册表 ID：" + id + "\n本地化名称：" + safeName);
    }

    private static String safeDisplayText(String value, String fallback) {
        String source = value == null || value.isBlank() ? fallback : value;
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < source.length(); i++) {
            char current = source.charAt(i);
            if (Character.isHighSurrogate(current)) {
                if (i + 1 < source.length() && Character.isLowSurrogate(source.charAt(i + 1))) {
                    safe.append(current).append(source.charAt(++i));
                }
            } else if (Character.isLowSurrogate(current) || Character.isISOControl(current)) {
                // Drop malformed UTF-16 and control characters from third-party localization text.
            } else {
                safe.append(current);
            }
        }
        return safe.isEmpty() ? fallback : safe.toString();
    }

    static <T> T resolveExact(ChatReference reference, ChatReference.Kind expected,
                                      Function<ResourceLocation, T> lookup,
                                      Function<T, ResourceLocation> keyOf) {
        if (reference == null || reference.kind() != expected || !"registry".equals(reference.scope())) {
            throw staleReference();
        }
        ResourceLocation id = canonicalRegistryId(reference.id());
        if (id == null) throw staleReference();
        T resolved = lookup.apply(id);
        if (resolved == null || !id.equals(keyOf.apply(resolved))) throw staleReference();
        return resolved;
    }

    private static ResourceLocation canonicalRegistryId(String value) {
        if (value == null) return null;
        ResourceLocation parsed = ResourceLocation.tryParse(value);
        return parsed != null && parsed.toString().equals(value) ? parsed : null;
    }

    static String boundedQuery(String query) {
        if (query == null || query.isEmpty()) return "";
        int points = query.codePointCount(0, query.length());
        return points <= MAX_QUERY_CODE_POINTS
                ? query : query.substring(0, query.offsetByCodePoints(0, MAX_QUERY_CODE_POINTS));
    }

    private static int boundedLimit(int requested) {
        return Math.max(1, Math.min(ReferenceCatalog.PAGE_SIZE, requested));
    }

    private static void requireIngredientKind(ChatReference.Kind kind) {
        Objects.requireNonNull(kind, "kind");
        if (kind != ChatReference.Kind.ITEM && kind != ChatReference.Kind.BLOCK
                && kind != ChatReference.Kind.FLUID) {
            throw new IllegalArgumentException("Unsupported ingredient kind");
        }
    }

    private static void requireClientThread() {
        if (!Minecraft.getInstance().isSameThread()) {
            throw new IllegalStateException("Ingredient references must be read on the client thread");
        }
    }

    private static IllegalArgumentException staleReference() {
        return new IllegalArgumentException(STALE_REFERENCE);
    }

    static ReferenceCatalog.Page page(List<ChatReference> items, int offset, int limit,
                                     String engine, String notice) {
        return ReferenceCatalog.page(items, "", offset, boundedLimit(limit), engine, notice);
    }

    static String fallbackNotice() {
        return FALLBACK_NOTICE;
    }
}
