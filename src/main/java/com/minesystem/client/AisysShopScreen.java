package com.minesystem.client;

import com.minesystem.client.ui.AisysShopUi;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.net.ShopResultPacket;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

/**
 * The shop page: the server's catalogue, the player's balance and history. Goods and ledger are two views of
 * the same two columns (docs/DESIGN_SHOP_HUD_AMBER.html); the exchange sits at the foot of the chosen entry.
 *
 * <p>Nothing here decides a price, a limit or a balance; it shows {@link ClientShop}'s copy of what
 * the server said and sends requests. The page redraws whenever a new snapshot or result arrives.
 */
@OnlyIn(Dist.CLIENT)
public class AisysShopScreen extends AisysGuiScreen {

    public static final String PAGE = "screens/shop.html";
    private static final Logger LOGGER = LogUtils.getLogger();

    private final AisysShopUi.View view = new AisysShopUi.View();
    private final Runnable listener = this::onShopChanged;
    private Document liveDocument;

    public AisysShopScreen() {
        super(PAGE);
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    public static void open() {
        com.minesystem.client.ui.AuiPageTransition.navigate(AisysShopScreen::new, "");
    }

    @Override
    protected void init() {
        super.init();
        Document document = getLinkedDocument();
        liveDocument = document;
        if (document == null) {
            LOGGER.warn("[minesystem] shop page missing: {}", PAGE);
            return;
        }
        if (!markDocumentInitialized(document)) return;
        ClientShop.addListener(listener);
        on(document, "close", this::onClose);
        Element close = AuiDom.byId(document, "close");
        if (close != null) close.setAttribute("aria-label", AisysShopUi.t("minesystem.shop.close"));
        on(document, "tabGoods", () -> { view.ledgerOpen = false; redraw(); });
        on(document, "tabLedger", () -> { view.ledgerOpen = true; redraw(); });
        on(document, "quantityDown", () -> { view.quantity = Math.max(1, view.quantity - 1); redraw(); });
        on(document, "quantityUp", () -> { view.quantity = view.quantity + 1; redraw(); });
        on(document, "buy", this::buy);
        Element categories = AuiDom.byId(document, "categories");
        if (categories != null) categories.addEventListener("click", event -> {
            if (!(event.target instanceof Element target)) return;
            String id = attribute(target, "data-cat");
            if (id == null) return;
            view.category = "*".equals(id) ? AisysShopUi.CATEGORY_ALL : id;
            redraw();
        });
        Element grid = AuiDom.byId(document, "entries");
        if (grid != null) grid.addEventListener("click", event -> {
            if (!(event.target instanceof Element target)) return;
            String id = attribute(target, "data-entry");
            if (id != null) choose(id);
        });
        Element search = AuiDom.byId(document, "search");
        if (search != null) search.addEventListener("input", event -> {
            view.query = search.getValue() == null ? "" : search.getValue();
            redraw();
        });
        if (!ClientShop.requestRefresh() && !ClientShop.available())
            AisysShopUi.setStatus(document, AisysShopUi.t("minesystem.shop.unavailable"));
        redraw();
    }

    /** Shows an entry on the right; a locked or unaffordable one too, whose button then says why. */
    private void choose(String id) {
        if (ClientShop.entry(id) == null || id.equals(view.selectedId)) return;
        view.selectedId = id;
        view.quantity = 1;
        redraw();
    }

    private void buy() {
        if (view.busy || view.selectedId.isBlank()) return;
        var entry = ClientShop.entry(view.selectedId);
        if (entry == null || AisysShopUi.state(entry, ClientShop.balance()) != AisysShopUi.State.AVAILABLE) return;
        if (!ClientShop.buy(view.selectedId, view.quantity)) {
            AisysShopUi.setStatus(liveDocument, AisysShopUi.t("minesystem.shop.unavailable"));
            return;
        }
        view.busy = true;
        redraw();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        if (live()) AisysShopUi.tickFeedback(liveDocument, view, System.currentTimeMillis());
    }

    private void onShopChanged() {
        ShopResultPacket result = ClientShop.takeResult();
        if (result != null) {
            int boughtQty = Math.max(1, view.quantity);
            view.busy = false;
            if (result.ok()) view.quantity = 1;
            AisysShopUi.recordFeedback(view, result, boughtQty, System.currentTimeMillis());
            if (live()) AisysShopUi.setStatus(liveDocument, view.statusText, view.statusKind);
        }
        redraw();
    }

    private void redraw() {
        if (live()) AisysShopUi.render(liveDocument, view);
    }

    private boolean live() {
        Minecraft minecraft = Minecraft.getInstance();
        return liveDocument != null && !liveDocument.isDisposed() && minecraft != null && minecraft.screen == this;
    }

    @Override
    public void removed() {
        ClientShop.removeListener(listener);
        super.removed();
    }

    private static void on(Document document, String id, Runnable action) {
        Element element = AuiDom.byId(document, id);
        if (element != null) element.addEventListener("click", event -> action.run());
    }

    private static String attribute(Element element, String name) {
        Element current = element;
        for (int depth = 0; depth < 6 && current != null; depth++) {
            if (current.hasAttribute(name)) {
                String value = current.getAttribute(name);
                return value == null || value.isBlank() ? null : value;
            }
            current = current.parentElement;
        }
        return null;
    }
}
