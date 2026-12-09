package com.minesystem.client.ui;

import com.minesystem.client.AmberChatBackdrop;
import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.TryTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeChatEffectsContractTest {

    @AfterEach void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }
    private static final Path SCREEN_SOURCE = Path.of(
            "src/main/java/com/minesystem/client/AisysChatScreen.java");

    private static ClassTree screenClass() throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "contract test requires a JDK compiler");
        try (var files = compiler.getStandardFileManager(null, null, null)) {
            JavacTask task = (JavacTask) compiler.getTask(null, files, null,
                    List.of("-proc:none"), null, files.getJavaFileObjects(SCREEN_SOURCE.toFile()));
            CompilationUnitTree unit = task.parse().iterator().next();
            return (ClassTree) unit.getTypeDecls().stream()
                    .filter(ClassTree.class::isInstance)
                    .map(ClassTree.class::cast)
                    .filter(type -> type.getSimpleName().contentEquals("AisysChatScreen"))
                    .findFirst().orElseThrow();
        }
    }

    private static MethodTree method(ClassTree owner, String name) {
        return owner.getMembers().stream()
                .filter(MethodTree.class::isInstance)
                .map(MethodTree.class::cast)
                .filter(candidate -> candidate.getName().contentEquals(name))
                .findFirst().orElseThrow(() -> new AssertionError("missing method: " + name));
    }

    private static String select(MethodInvocationTree call) {
        Tree selected = call.getMethodSelect();
        if (selected instanceof MemberSelectTree member) {
            return member.getExpression() + "." + member.getIdentifier();
        }
        return selected.toString();
    }

    private static boolean matches(MethodInvocationTree call, String owner, String name) {
        String selected = select(call);
        return owner == null ? selected.equals(name)
                : selected.equals(owner + "." + name) || selected.endsWith("." + owner + "." + name);
    }

    private static List<Boolean> calls(Tree body, String owner, String name) {
        List<Boolean> conditional = new ArrayList<>();
        new TreeScanner<Void, Boolean>() {
            @Override public Void visitIf(IfTree branch, Boolean nested) {
                scan(branch.getCondition(), nested);
                scan(branch.getThenStatement(), true);
                scan(branch.getElseStatement(), true);
                return null;
            }

            @Override public Void visitMethodInvocation(MethodInvocationTree call, Boolean nested) {
                if (matches(call, owner, name)) conditional.add(Boolean.TRUE.equals(nested));
                return super.visitMethodInvocation(call, nested);
            }
        }.scan(body, false);
        return conditional;
    }

    private static void assertCall(Tree body, String owner, String name) {
        assertFalse(calls(body, owner, name).isEmpty(), owner + "." + name + " must remain wired");
    }

    private static void assertUnconditionalCall(Tree body, String owner, String name) {
        assertTrue(calls(body, owner, name).contains(false),
                owner + "." + name + " must run outside effect-control conditionals");
    }

    @Test void nativeScreenKeepsSkyPortraitExpressionsAndStreamOnTheNormalPath() throws Exception {
        ClassTree screen = screenClass();

        // Ensure the screen cannot bind or consult the removed diagnostic state.
        List<String> forbidden = List.of("EFFECTS", "ChatEffectsControls", "skyEnabled", "portraitEnabled");
        new TreeScanner<Void, Void>() {
            @Override public Void visitIdentifier(IdentifierTree node, Void unused) {
                assertFalse(forbidden.contains(node.getName().toString()), node.getName().toString());
                return super.visitIdentifier(node, unused);
            }
        }.scan(screen, null);

        MethodTree init = method(screen, "init");
        assertCall(init, "AmberSkyControls", "bind");
        assertUnconditionalCall(init, null, "configurePortrait");

        MethodTree render = method(screen, "render");
        assertUnconditionalCall(render, "AmberChatBackdrop", "render");
        assertUnconditionalCall(render, null, "flushStream");
        assertUnconditionalCall(render, "AisysPortraitStage", "tick");

        MethodTree configurePortrait = method(screen, "configurePortrait");
        assertCall(configurePortrait, "AisysPortraitStage", "uninstall");
        assertCall(configurePortrait, "AisysPortraitStage", "updateName");
        assertCall(configurePortrait, "AisysPortraitStage", "available");
        assertCall(configurePortrait, "AisysPortraitStage", "install");
        assertCall(configurePortrait, "AisysChatUi", "applyPortrait");

        List<TryTree> portraitSetup = new ArrayList<>();
        new TreeScanner<Void, Void>() {
            @Override public Void visitTry(TryTree attempt, Void unused) {
                portraitSetup.add(attempt);
                return super.visitTry(attempt, unused);
            }
        }.scan(configurePortrait, null);
        assertEquals(1, portraitSetup.size());
        assertFalse(portraitSetup.get(0).getCatches().isEmpty());
        CatchTree failure = portraitSetup.get(0).getCatches().get(0);
        assertCall(failure.getBlock(), "AisysPortraitStage", "uninstall");

        assertCall(method(screen, "attachToRunningReply"), "AisysPortraitStage", "play");
        assertCall(method(screen, "flushAttached"), "AisysPortraitStage", "play");
        assertCall(method(screen, "flushStream"), "AisysPortraitStage", "play");
    }

    @Test void skyModeButtonsAndSplitExpressionTagsStillBehave() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 480);
        try {
            List<AmberChatBackdrop.Mode> selected = new ArrayList<>();
            AmberSkyControls.bind(document, AmberChatBackdrop.Mode.FLOW, selected::add);
            Element staticMode = document.getElementById(AmberSkyControls.id(AmberChatBackdrop.Mode.STATIC));
            assertNotNull(staticMode, "sky mode controls remain available");
            staticMode.dispatchEvent(new Event(staticMode, "click", true));
            assertEquals(List.of(AmberChatBackdrop.Mode.STATIC), selected);
            assertEquals("true", staticMode.getAttribute("aria-pressed"));

            AmberChatBackdrop.Layout layout = AmberChatBackdrop.layout(480, 270);
            assertFalse(layout.stars().isEmpty());
            assertFalse(layout.segments().isEmpty());
            assertEquals(1.0, AmberChatBackdrop.reveal(AmberChatBackdrop.Mode.STATIC, 12, 0));
            assertEquals(-1.0, AmberChatBackdrop.meteorProgress(AmberChatBackdrop.Mode.STATIC, 18));

            ExpressionTagStream tag = new ExpressionTagStream();
            assertNull(tag.accept("[e:sm"));
            assertTrue(tag.isHoldingBack("[e:sm"));
            assertEquals("smile", tag.accept("[e:smile] 你好"));
            assertEquals("你好", tag.displayText("[e:smile] 你好"));
        } finally {
            document.disposeLifecycle();
        }
    }
}
