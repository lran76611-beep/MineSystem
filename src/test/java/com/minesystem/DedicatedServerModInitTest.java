package com.minesystem;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A dedicated server crashed while constructing the mod: {@code MinecraftForge.EVENT_BUS.register(this)}
 * makes Forge reflect over every method of {@link AisysMod}, which resolves their signature types, and
 * {@code getSources()} returns the client-only {@code LlmSources} - Forge refuses to load it on
 * DEDICATED_SERVER and mod construction fails. Whatever AisysMod registers on a common bus must not
 * name a client-only type in any method signature.
 */
class DedicatedServerModInitTest
{
    private static final Path SRC = Path.of("src/main/java");
    private static final Pattern ONLY_IN_CLIENT = Pattern.compile("@OnlyIn\\(\\s*(Dist\\.)?CLIENT\\s*\\)");
    private static final Pattern TYPE_DECL = Pattern.compile("(?m)^\\s*(public\\s+|final\\s+|abstract\\s+)*(class|interface|enum|record)\\s+\\w+");
    private static final Pattern METHOD_SIG = Pattern.compile(
            "(?m)^\\s*(public|private|protected)[^=;{]*\\(([^)]*)\\)\\s*(throws[^{]*)?\\{");

    @Test
    void modClassRegisteredOnEventBusDoesNotExposeClientOnlyTypes() throws IOException
    {
        String mod = Files.readString(SRC.resolve("com/minesystem/AisysMod.java"))
                .replaceAll("(?s)/\\*.*?\\*/", "")
                .replaceAll("//[^\\n]*", "");
        boolean registersSelf = mod.replaceAll("\\s+", "").contains("EVENT_BUS.register(this)");
        if (!registersSelf) {
            return;
        }
        TreeSet<String> clientOnly = clientOnlyTypes();
        List<String> offending = new ArrayList<>();
        Matcher m = METHOD_SIG.matcher(mod);
        while (m.find()) {
            String sig = m.group().trim();
            for (String type : clientOnly) {
                String simple = type.substring(type.lastIndexOf('.') + 1);
                if (Pattern.compile("\\b" + Pattern.quote(simple) + "\\b").matcher(sig).find()) {
                    offending.add(simple + " in: " + sig);
                }
            }
        }
        assertTrue(offending.isEmpty(),
                "AisysMod registers itself on MinecraftForge.EVENT_BUS, so Forge reflects over its methods;"
                        + " client-only types in their signatures crash a dedicated server: " + offending);
    }

    /**
     * The dedicated server loads the shop through ShopService; it looked items up via the client-only
     * KnowledgeSupport, so the server logged "shop could not be loaded" and had no shop. Shop classes
     * that are not themselves client-only must not reference a client-only type.
     */
    @Test
    void serverShopClassesDoNotReferenceClientOnlyTypes() throws IOException
    {
        TreeSet<String> clientOnly = clientOnlyTypes();
        List<String> offending = new ArrayList<>();
        try (Stream<Path> files = Files.list(SRC.resolve("com/minesystem/shop"))) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                String rel = SRC.relativize(f).toString().replace('\\', '/');
                String self = rel.substring(0, rel.length() - ".java".length()).replace('/', '.');
                if (clientOnly.contains(self)) {
                    continue;
                }
                String text = Files.readString(f)
                        .replaceAll("(?s)/\\*.*?\\*/", "")
                        .replaceAll("//[^\\n]*", "");
                for (String type : clientOnly) {
                    String pkg = type.substring(0, type.lastIndexOf('.'));
                    String simple = type.substring(type.lastIndexOf('.') + 1);
                    boolean qualified = text.contains(type);
                    boolean imported = text.contains("import " + type + ";")
                            || (pkg.equals(self.substring(0, self.lastIndexOf('.')))
                                && Pattern.compile("\\b" + Pattern.quote(simple) + "\\b").matcher(text).find());
                    if (qualified || imported) {
                        offending.add(f.getFileName() + " -> " + simple);
                    }
                }
            }
        }
        assertTrue(offending.isEmpty(), "server-side shop code references client-only types: " + offending);
    }

    /** Fully qualified names of top-level types annotated {@code @OnlyIn(Dist.CLIENT)}. */
    private static TreeSet<String> clientOnlyTypes() throws IOException
    {
        TreeSet<String> out = new TreeSet<>();
        try (Stream<Path> files = Files.walk(SRC)) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                String text = Files.readString(f);
                Matcher decl = TYPE_DECL.matcher(text);
                if (!decl.find()) {
                    continue;
                }
                if (ONLY_IN_CLIENT.matcher(text.substring(0, decl.start())).find()) {
                    String rel = SRC.relativize(f).toString().replace('\\', '/');
                    out.add(rel.substring(0, rel.length() - ".java".length()).replace('/', '.'));
                }
            }
        }
        return out;
    }
}
