package com.minesystem.client.ui;

import com.minesystem.client.ClientShop;
import com.minesystem.knowledge.ReceiptText;
import com.minesystem.net.ShopResultPacket;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Draws the shop page from the client's copy of the server's snapshot, in the knowledge-card layout of
 * docs/DESIGN_SHOP_HUD_AMBER.html: goods on the left (search, category chips, rows), the chosen entry on a
 * paper panel to the right with the exchange at its foot; the ledger is the same two columns, sums by
 * source on the left and a timeline on the right.
 *
 * <p>States are written as inline styles, not classes: this engine does not recompute a rule when a class
 * changes. The decisions behind them ({@link #state}, {@link #filter}, {@link #buyLabel}, {@link #sums})
 * are pure so they can be tested without a document.
 */
public final class AisysShopUi {

    public static final String CATEGORY_ALL = "";
    public static final long RECEIPT_DWELL_MS = 4500L;
    public static final long BUY_STAMP_MS = 1400L;
    public static final long WALLET_PULSE_MS = 600L;
    public static final long WALLET_DELTA_MS = 1200L;
    public static final long STATUS_DWELL_MS = 4500L;

    private AisysShopUi() {
    }

    /** What the page is showing; owned by the screen. */
    public static final class View {
        public record Feedback(
                boolean ok,
                String entryId,
                String itemTitle,
                String iconSrc,
                long spent,
                String message,
                long startedAtMs) { }

        public String category = CATEGORY_ALL;
        public String query = "";
        /** The ledger's two columns instead of the goods'. */
        public boolean ledgerOpen;
        /** The entry on the right-hand panel; the first shown entry when blank or filtered away. */
        public String selectedId = "";
        public int quantity = 1;
        public boolean busy;
        public Feedback feedback;
        public long statusStartedAtMs;
        public String statusKind = "info";
        public String statusText = "";
        boolean feedbackPainted;
        long paintedFeedbackStartMs = -1L;
        boolean paintedReceiptVisible;
        boolean paintedBuyStamped;
        boolean paintedWalletPulsing;
        boolean paintedWalletTail;
        boolean paintedDeltaVisible;
        boolean paintedRowConfirmed;
        String paintedStatusText = "";
        String paintedStatusKind = "";
        boolean paintedStatusVisible;
    }

    /** How an entry can be bought right now. */
    public enum State { AVAILABLE, SHORT, SOLD_OUT, LOCKED }

    public static State state(JsonObject entry, long balance) {
        if (entry.has("lockedBy") && entry.getAsJsonArray("lockedBy").size() > 0) return State.LOCKED;
        if (entry.has("limit") && ClientShop.num(entry, "bought", 0) >= ClientShop.num(entry, "limit", 0))
            return State.SOLD_OUT;
        if (ClientShop.num(entry, "price", 0) > balance) return State.SHORT;
        return State.AVAILABLE;
    }

    /** The most of an entry that can be bought at once: limit left, what the balance covers, and 64. */
    public static int maxQuantity(JsonObject entry, long balance) {
        long price = Math.max(1, ClientShop.num(entry, "price", 1));
        long max = Math.min(64, balance / price);
        if (entry.has("limit")) max = Math.min(max, ClientShop.num(entry, "limit", 0) - ClientShop.num(entry, "bought", 0));
        return (int) Math.max(0, max);
    }

    /** Entries in a category (all when blank) whose name, description or item id contains the query. */
    public static List<JsonObject> filter(JsonArray entries, String category, String query,
                                          java.util.function.Function<JsonObject, String> names) {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<JsonObject> result = new ArrayList<>();
        for (JsonElement element : entries) {
            JsonObject entry = element.getAsJsonObject();
            if (category != null && !category.isBlank() && !category.equals(categoryOf(entry))) continue;
            if (!needle.isEmpty()) {
                String haystack = (names.apply(entry) + " " + ClientShop.entryDescription(entry) + " "
                        + ClientShop.str(entry, "item") + " " + ClientShop.str(entry, "id")).toLowerCase(Locale.ROOT);
                if (!haystack.contains(needle)) continue;
            }
            result.add(entry);
        }
        return result;
    }

    /** An entry's category, or "other" when it names none the catalogue declares. */
    static String categoryOf(JsonObject entry) {
        String category = ClientShop.str(entry, "category");
        for (JsonElement element : ClientShop.categories()) {
            if (ClientShop.str(element.getAsJsonObject(), "id").equals(category)) return category;
        }
        return "other";
    }

    // ---- drawing -----------------------------------------------------------

    public static void render(Document document, View view) {
        long nowMs = view != null && view.feedback != null ? view.feedback.startedAtMs() : 0L;
        render(document, view, nowMs);
    }

    public static void render(Document document, View view, long nowMs) {
        if (document == null || document.isDisposed()) return;
        Document.runWithContext(document, () -> {
            renderHeader(document, view);
            show(AuiDom.byId(document, "goodsSide"), !view.ledgerOpen);
            show(AuiDom.byId(document, "detail"), !view.ledgerOpen);
            show(AuiDom.byId(document, "ledgerSide"), view.ledgerOpen);
            show(AuiDom.byId(document, "ledgerPaper"), view.ledgerOpen);
            if (view.ledgerOpen) {
                renderLedger(document);
            } else {
                List<JsonObject> shown = filter(ClientShop.entries(), view.category, view.query, ClientShop::entryName);
                view.selectedId = selected(shown, view.selectedId);
                renderCategories(document, view);
                renderEntries(document, view, shown);
                renderEarnNote(document);
                renderDetail(document, view);
            }
            if (view.feedback != null) {
                view.paintedFeedbackStartMs = -1L;
            }
            tickFeedback(document, view, nowMs);
        });
    }

    public static void setStatus(Document document, String text) {
        setStatus(document, text, "info");
    }

    public static void setStatus(Document document, String text, String kind) {
        if (document == null || document.isDisposed()) return;
        Element status = AuiDom.byId(document, "status");
        if (status == null) return;
        String clean = text == null ? "" : text.trim();
        AuiDom.setText(status, clean);
        status.setAttribute("title", clean);
        if (clean.isEmpty()) {
            status.setInlineStyleProperty("display", "none");
            AuiDom.touch(status);
            return;
        }
        boolean night = AisysPageTheme.isNight(document);
        String resolvedKind = kind == null ? "info" : kind;
        String bg;
        String color;
        String border;
        switch (resolvedKind) {
            case "success" -> {
                bg = night ? "#283B38" : "#E6F1E9";
                color = night ? "#9ACA9F" : "#56846A";
                border = night ? "1px solid rgba(154, 202, 159, 0.36)" : "1px solid rgba(86, 132, 106, 0.40)";
            }
            case "error" -> {
                bg = night ? "#3A232A" : "#F3E2E3";
                color = night ? "#E58C97" : "#9A3442";
                border = night ? "1px solid rgba(229, 140, 151, 0.36)" : "1px solid rgba(154, 52, 66, 0.40)";
            }
            default -> {
                bg = night ? "rgba(232, 182, 90, 0.16)" : "rgba(217, 164, 65, 0.14)";
                color = night ? "#F2D16B" : "#8A5C14";
                border = night ? "1px solid rgba(232, 182, 90, 0.30)" : "1px solid rgba(180, 123, 32, 0.30)";
            }
        }
        status.setInlineStyleProperty("display", "inline-flex");
        status.setInlineStyleProperty("background", bg);
        status.setInlineStyleProperty("color", color);
        status.setInlineStyleProperty("border", border);
        AuiDom.touch(status);
    }

    /** Records a purchase result onto the view for the 3-layer celebration. */
    public static void recordFeedback(View view, ShopResultPacket result, int boughtQty, long nowMs) {
        if (view == null || result == null) return;
        JsonObject entry = ClientShop.entry(result.entryId());
        String baseName = entry != null ? ClientShop.entryName(entry) : result.entryId();
        int qty = Math.max(1, boughtQty);
        String itemTitle = baseName;
        if (entry != null && "item".equals(ClientShop.str(entry, "type"))) {
            long totalCount = Math.max(1L, ClientShop.num(entry, "count", 1)) * qty;
            if (totalCount > 1) itemTitle = baseName + " ×" + totalCount;
        } else if (qty > 1) {
            itemTitle = baseName + " ×" + qty;
        }
        String iconSrc = entry != null ? ClientShop.str(entry, "icon") : "";
        String message = result.ok() ? t(result.key(), result.spent()) : t(result.key());
        view.feedback = new View.Feedback(result.ok(), result.entryId(), itemTitle, iconSrc, result.spent(), message, nowMs);
        view.statusKind = result.ok() ? "success" : "error";
        view.statusText = result.ok() ? (isChineseUi() ? "已发往背包" : "Sent to inventory") : message;
        view.statusStartedAtMs = nowMs;
    }

    /** Returns true when no celebration or status is active and no stale visual state needs clearing. */
    public static boolean isIdleFeedbackNoOp(View view) {
        return view != null
                && view.feedback == null
                && view.statusStartedAtMs == 0L
                && !view.feedbackPainted
                && !view.paintedStatusVisible;
    }

    /** Advances and paints the 3-layer redemption celebration for {@code nowMs}. */
    public static void tickFeedback(Document document, View view, long nowMs) {
        if (document == null || document.isDisposed() || view == null) return;
        if (isIdleFeedbackNoOp(view)) return;
        Document.runWithContext(document, () -> {
            boolean night = AisysPageTheme.isNight(document);
            View.Feedback fb = view.feedback;
            long elapsed = fb == null ? -1L : nowMs - fb.startedAtMs();

            if (view.statusStartedAtMs > 0L && nowMs - view.statusStartedAtMs >= STATUS_DWELL_MS) {
                view.statusStartedAtMs = 0L;
                view.statusText = "";
            }
            boolean shouldShowStatus = view.statusStartedAtMs > 0L
                    && view.statusText != null && !view.statusText.isBlank();
            String desiredKind = view.statusKind == null ? "info" : view.statusKind;
            if (shouldShowStatus != view.paintedStatusVisible
                    || (shouldShowStatus && (!view.statusText.equals(view.paintedStatusText)
                    || !desiredKind.equals(view.paintedStatusKind)))) {
                if (shouldShowStatus) {
                    setStatus(document, view.statusText, desiredKind);
                    view.paintedStatusText = view.statusText;
                    view.paintedStatusKind = desiredKind;
                } else {
                    setStatus(document, "");
                    view.paintedStatusText = "";
                    view.paintedStatusKind = "";
                }
                view.paintedStatusVisible = shouldShowStatus;
            }

            boolean active = fb != null && elapsed >= 0L && elapsed < RECEIPT_DWELL_MS;
            boolean newFeedback = active && fb.startedAtMs() != view.paintedFeedbackStartMs;
            boolean receiptVisible = active && !view.ledgerOpen && fb.entryId().equals(view.selectedId);
            boolean buyStamped = active && fb.ok() && !view.ledgerOpen
                    && fb.entryId().equals(view.selectedId) && elapsed < BUY_STAMP_MS;
            boolean walletPulsing = active && fb.ok() && fb.spent() > 0 && elapsed < WALLET_PULSE_MS;
            boolean walletTail = walletPulsing && elapsed >= WALLET_PULSE_MS - 200L;
            boolean deltaVisible = active && fb.ok() && fb.spent() > 0 && elapsed < WALLET_DELTA_MS;
            boolean rowConfirmed = active && fb.ok() && !view.ledgerOpen && elapsed < BUY_STAMP_MS;

            if (receiptVisible != view.paintedReceiptVisible || (receiptVisible && newFeedback)) {
                paintReceipt(document, fb, receiptVisible, night);
                view.paintedReceiptVisible = receiptVisible;
            }
            if (buyStamped != view.paintedBuyStamped || (buyStamped && newFeedback)) {
                paintBuyStamp(document, view, fb, buyStamped, night);
                view.paintedBuyStamped = buyStamped;
            }
            if (walletPulsing != view.paintedWalletPulsing || walletTail != view.paintedWalletTail) {
                paintWalletPulse(document, walletPulsing, walletTail, night);
                view.paintedWalletPulsing = walletPulsing;
                view.paintedWalletTail = walletTail;
            }
            if (deltaVisible != view.paintedDeltaVisible || (deltaVisible && newFeedback)) {
                paintWalletDelta(document, fb, deltaVisible, night);
                view.paintedDeltaVisible = deltaVisible;
            }
            if (rowConfirmed != view.paintedRowConfirmed || (rowConfirmed && newFeedback)) {
                paintRowConfirmation(document, view, fb, rowConfirmed, night);
                view.paintedRowConfirmed = rowConfirmed;
            }

            view.paintedFeedbackStartMs = active ? fb.startedAtMs() : -1L;
            view.feedbackPainted = receiptVisible || buyStamped || walletPulsing || deltaVisible || rowConfirmed;
            if (fb != null && elapsed >= RECEIPT_DWELL_MS) {
                view.feedback = null;
            }
        });
    }

    private static void paintReceipt(Document document, View.Feedback fb, boolean visible, boolean night) {
        Element receipt = AuiDom.byId(document, "buyReceipt");
        if (receipt == null) return;
        if (!visible) {
            receipt.setInlineStyleProperty("display", "none");
            restoreCompactDetail(document, fb);
            AuiDom.touch(receipt);
            return;
        }
        boolean ok = fb.ok();
        boolean zh = isChineseUi();
        String title = ok
                ? "✓ " + (zh ? "兑换成功" : "Redeemed") + " · " + fb.itemTitle()
                : "✕ " + (zh ? "兑换失败" : "Failed") + " · " + fb.itemTitle();
        String sub = ok
                ? "−" + fb.spent() + " " + ClientShop.currencyName() + " · " + (zh ? "已发往背包" : "Sent to inventory")
                : fb.message();
        AuiDom.setText(AuiDom.byId(document, "buyReceiptTitle"), title);
        AuiDom.setText(AuiDom.byId(document, "buyReceiptSub"), sub);

        Element iconBox = AuiDom.byId(document, "buyReceiptIconBox");
        Element icon = AuiDom.byId(document, "buyReceiptIcon");
        boolean hasIcon = fb.iconSrc() != null && !fb.iconSrc().isBlank();
        if (iconBox != null) {
            iconBox.setInlineStyleProperty("display", hasIcon ? "flex" : "none");
            if (ok) {
                iconBox.setInlineStyleProperty("background", night ? "rgba(154, 202, 159, 0.10)" : "rgba(86, 132, 106, 0.10)");
                iconBox.setInlineStyleProperty("border", night ? "1px solid rgba(154, 202, 159, 0.24)" : "1px solid rgba(86, 132, 106, 0.28)");
            } else {
                iconBox.setInlineStyleProperty("background", night ? "rgba(229, 140, 151, 0.10)" : "rgba(154, 52, 66, 0.08)");
                iconBox.setInlineStyleProperty("border", night ? "1px solid rgba(229, 140, 151, 0.24)" : "1px solid rgba(154, 52, 66, 0.26)");
            }
            AuiDom.touch(iconBox);
        }
        if (icon != null && hasIcon) icon.setAttribute("src", fb.iconSrc());

        if (ok) {
            receipt.setInlineStyleProperty("background", night
                    ? "linear-gradient(180deg, #2D433F, #283B38)"
                    : "linear-gradient(180deg, #EEF5EF, #E6F1E9)");
            receipt.setInlineStyleProperty("border", night
                    ? "1px solid rgba(154, 202, 159, 0.36)"
                    : "1px solid rgba(86, 132, 106, 0.40)");
            receipt.setInlineStyleProperty("border-left", night ? "3px solid #E8B65A" : "3px solid #D9A441");
            receipt.setInlineStyleProperty("color", night ? "#CFE8D2" : "#2F5A43");
            Element subEl = AuiDom.byId(document, "buyReceiptSub");
            if (subEl != null) subEl.setInlineStyleProperty("color", night ? "#F2D16B" : "#B47B20");
        } else {
            receipt.setInlineStyleProperty("background", night
                    ? "linear-gradient(180deg, #43282F, #3A232A)"
                    : "linear-gradient(180deg, #F8ECEC, #F3E2E3)");
            receipt.setInlineStyleProperty("border", night
                    ? "1px solid rgba(229, 140, 151, 0.36)"
                    : "1px solid rgba(154, 52, 66, 0.40)");
            receipt.setInlineStyleProperty("border-left", night ? "3px solid #E58C97" : "3px solid #9A3442");
            receipt.setInlineStyleProperty("color", night ? "#E58C97" : "#9A3442");
            Element subEl = AuiDom.byId(document, "buyReceiptSub");
            if (subEl != null) subEl.setInlineStyleProperty("color", night ? "#A3AAC2" : "#76748A");
        }
        receipt.setInlineStyleProperty("display", "flex");
        if (isCompactHeight(document)) {
            collapseForCompactReceipt(document);
        } else {
            restoreCompactDetail(document, fb);
        }
        AuiDom.touch(receipt);
    }

    private static boolean isCompactHeight(Document document) {
        try {
            var size = document.getViewportSize();
            return size != null && size.height() <= 440;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void collapseForCompactReceipt(Document document) {
        for (String id : new String[]{"detailQuote", "detailDesc", "detailSpecs", "detailSpacer"}) {
            Element el = AuiDom.byId(document, id);
            if (el != null) {
                el.setInlineStyleProperty("display", "none");
                AuiDom.touch(el);
            }
        }
    }

    private static void restoreCompactDetail(Document document, View.Feedback fb) {
        JsonObject entry = fb == null || fb.entryId() == null ? null : ClientShop.entry(fb.entryId());
        if (entry != null) {
            String line = ClientShop.entryLine(entry);
            String description = ClientShop.entryDescription(entry);
            show(AuiDom.byId(document, "detailQuote"), !line.isBlank());
            boolean ownDescription = !description.isBlank() && !description.equals(line);
            Element desc = AuiDom.byId(document, "detailDesc");
            if (desc != null) desc.setInlineStyleProperty("display", ownDescription ? "block" : "none");
        }
        Element specs = AuiDom.byId(document, "detailSpecs");
        if (specs != null) {
            specs.setInlineStyleProperty("display", isCompactHeight(document) ? "none" : "flex");
            AuiDom.touch(specs);
        }
        Element spacer = AuiDom.byId(document, "detailSpacer");
        if (spacer != null) {
            spacer.setInlineStyleProperty("display", "block");
            AuiDom.touch(spacer);
        }
    }

    private static void paintBuyStamp(Document document, View view, View.Feedback fb, boolean stamped, boolean night) {
        Element buy = AuiDom.byId(document, "buy");
        if (buy == null) return;
        if (stamped) {
            if (!buy.getClassList().contains("is-stamped")) buy.getClassList().add("is-stamped");
            AuiDom.setText(buy, "✓ " + fb.itemTitle());
            buy.setInlineStyleProperty("background", night ? "#283B38" : "#E6F1E9");
            buy.setInlineStyleProperty("color", night ? "#9ACA9F" : "#56846A");
            buy.setInlineStyleProperty("border-color", night ? "rgba(154, 202, 159, 0.50)" : "rgba(86, 132, 106, 0.55)");
            buy.setInlineStyleProperty("letter-spacing", "0.04em");
            AuiDom.touch(buy);
            return;
        }
        if (buy.getClassList().contains("is-stamped")) buy.getClassList().remove("is-stamped");
        JsonObject entry = view.selectedId.isBlank() ? null : ClientShop.entry(view.selectedId);
        if (entry == null) return;
        long balance = ClientShop.balance();
        State state = state(entry, balance);
        boolean enabled = !view.busy && state == State.AVAILABLE;
        AuiDom.setText(buy, buyLabel(entry, state, balance, view.busy));
        buy.setInlineStyleProperty("background", enabled ? "var(--amber)" : "var(--silver)");
        buy.setInlineStyleProperty("border-color", enabled ? "var(--amber)" : "var(--line)");
        buy.setInlineStyleProperty("color", enabled ? "#2F2B33" : "var(--ink-soft)");
        buy.setInlineStyleProperty("letter-spacing", state == State.AVAILABLE ? "0.2em" : "0.02em");
        AuiDom.touch(buy);
    }

    private static void paintWalletPulse(Document document, boolean pulse, boolean tail, boolean night) {
        Element wallet = AuiDom.byId(document, "wallet");
        if (wallet == null) return;
        if (pulse) {
            String border = tail
                    ? (night ? "#9ACA9F" : "#56846A")
                    : (night ? "#E8B65A" : "#D9A441");
            wallet.setInlineStyleProperty("border", "1px solid " + border);
            wallet.setInlineStyleProperty("box-shadow", night
                    ? "0 0 14px rgba(232, 182, 90, 0.40)"
                    : "0 0 12px rgba(217, 164, 65, 0.45)");
            wallet.setInlineStyleProperty("background", night
                    ? "rgba(232, 182, 90, 0.14)"
                    : "rgba(217, 164, 65, 0.12)");
        } else {
            wallet.setInlineStyleProperty("border", "1px solid var(--amber)");
            wallet.setInlineStyleProperty("box-shadow", "none");
            wallet.setInlineStyleProperty("background", "var(--amber-soft)");
        }
        AuiDom.touch(wallet);
    }

    private static void paintWalletDelta(Document document, View.Feedback fb, boolean deltaVisible, boolean night) {
        Element delta = AuiDom.byId(document, "walletDelta");
        if (delta == null) return;
        if (deltaVisible && fb != null) {
            if (!delta.getClassList().contains("is-rising")) delta.getClassList().add("is-rising");
            AuiDom.setText(delta, "−" + fb.spent());
            delta.setInlineStyleProperty("color", night ? "#F2D16B" : "#B47B20");
            delta.setInlineStyleProperty("display", "inline-flex");
        } else {
            if (delta.getClassList().contains("is-rising")) delta.getClassList().remove("is-rising");
            delta.setInlineStyleProperty("display", "none");
        }
        AuiDom.touch(delta);
    }

    private static void paintRowConfirmation(Document document, View view, View.Feedback fb, boolean confirmed, boolean night) {
        Element list = AuiDom.byId(document, "entries");
        if (list == null || fb == null) return;
        Element row = list.querySelector("[data-entry=\"" + fb.entryId() + "\"]");
        if (row == null) return;
        JsonObject entry = ClientShop.entry(fb.entryId());
        if (entry == null) return;
        if (confirmed) {
            row.setInlineStyleProperty("background", night ? "rgba(154, 202, 159, 0.12)" : "rgba(86, 132, 106, 0.12)");
            row.setInlineStyleProperty("border-left", "3px solid " + (night ? "#9ACA9F" : "#56846A"));
            AuiDom.touch(row);
        } else {
            paintRowSelection(row, state(entry, ClientShop.balance()), fb.entryId().equals(view.selectedId));
        }
    }

    private static boolean isChineseUi() {
        return "商店".equals(t("minesystem.shop.title"));
    }

    /** The entry to show on the right: the one chosen if it is still listed, else the first listed, else none. */
    static String selected(List<JsonObject> shown, String chosen) {
        for (JsonObject entry : shown) if (ClientShop.str(entry, "id").equals(chosen)) return chosen;
        return shown.isEmpty() ? "" : ClientShop.str(shown.get(0), "id");
    }

    static void renderHeader(Document document, View view) {
        AuiDom.setText(AuiDom.byId(document, "pageTitle"), t("minesystem.shop.title"));
        AuiDom.setText(AuiDom.byId(document, "balance"), Long.toString(ClientShop.balance()));
        AuiDom.setText(AuiDom.byId(document, "currency"), ClientShop.currencyName());
        AuiDom.setText(AuiDom.byId(document, "tabGoods"), t("minesystem.shop.tab.goods"));
        AuiDom.setText(AuiDom.byId(document, "tabLedger"), t("minesystem.shop.ledger"));
        paintTab(AuiDom.byId(document, "tabGoods"), !view.ledgerOpen);
        paintTab(AuiDom.byId(document, "tabLedger"), view.ledgerOpen);
        Element search = AuiDom.byId(document, "search");
        if (search != null) search.setAttribute("placeholder", t("minesystem.shop.search"));
    }

    private static void paintTab(Element tab, boolean on) {
        if (tab == null) return;
        tab.setInlineStyleProperty("background", on ? "var(--paper)" : "transparent");
        tab.setInlineStyleProperty("color", on ? "var(--ink)" : "var(--ink-soft)");
        tab.setInlineStyleProperty("font-weight", on ? "bold" : "normal");
        tab.setInlineStyleProperty("box-shadow", on ? "var(--aisys-shadow-sm)" : "none");
        tab.setAttribute("aria-pressed", Boolean.toString(on));
        AuiDom.touch(tab);
    }

    private static void show(Element element, boolean shown) {
        if (element == null) return;
        String wanted = shown ? "flex" : "none";
        if (wanted.equals(element.getInlineStylePropertyValue("display"))) return;
        element.setInlineStyleProperty("display", wanted);
        AuiDom.touch(element);
        if (element.parentElement != null) AuiDom.childrenChanged(element.parentElement);
    }

    static void renderCategories(Document document, View view) {
        Element list = AuiDom.byId(document, "categories");
        if (list == null) return;
        list.setTextContent("");
        JsonArray entries = ClientShop.entries();
        list.appendChild(chip(document, CATEGORY_ALL, t("minesystem.shop.all"), entries.size(), view));
        for (JsonElement element : ClientShop.categories()) {
            JsonObject category = element.getAsJsonObject();
            String id = ClientShop.str(category, "id");
            int count = filter(entries, id, "", ClientShop::entryName).size();
            if (count == 0) continue;
            list.appendChild(chip(document, id, ClientShop.labelOf(category, "label", "labelKey", id), count, view));
        }
        int other = filter(entries, "other", "", ClientShop::entryName).size();
        if (other > 0) list.appendChild(chip(document, "other", t("minesystem.shop.other"), other, view));
        AuiDom.childrenChanged(list);
    }

    private static Element chip(Document document, String id, String label, int count, View view) {
        Element chip = AuiDom.create(document, "div", "shop-chip");
        chip.setAttribute("data-cat", id.isEmpty() ? "*" : id);
        Element name = AuiDom.create(document, "span", null);
        name.setTextContent(label);
        chip.appendChild(name);
        Element n = AuiDom.create(document, "span", "chip-n");
        n.setTextContent(Integer.toString(count));
        chip.appendChild(n);
        boolean selected = id.equals(view.category);
        chip.setInlineStyleProperty("background", selected ? "var(--amber-soft)" : "transparent");
        chip.setInlineStyleProperty("border-color", selected ? "var(--amber)" : "var(--line)");
        chip.setInlineStyleProperty("color", selected ? "var(--ink)" : "var(--ink-soft)");
        return chip;
    }

    static void renderEntries(Document document, View view, List<JsonObject> shown) {
        Element list = AuiDom.byId(document, "entries");
        if (list == null) return;
        long balance = ClientShop.balance();
        List<Element> existing = list.querySelectorAll(".shop-row");
        if (!shown.isEmpty() && existing.size() == shown.size() && sameEntries(existing, shown, balance)) {
            for (int i = 0; i < shown.size(); i++) {
                JsonObject entry = shown.get(i);
                paintRowSelection(existing.get(i), state(entry, balance),
                        ClientShop.str(entry, "id").equals(view.selectedId));
            }
            return;
        }
        list.setTextContent("");
        if (shown.isEmpty()) {
            Element empty = AuiDom.create(document, "div", "shop-empty");
            empty.setTextContent(t(ClientShop.available() ? "minesystem.shop.empty" : "minesystem.shop.unavailable"));
            list.appendChild(empty);
        }
        for (int i = 0; i < shown.size(); i++) {
            JsonObject entry = shown.get(i);
            Element r = row(document, entry, balance, ClientShop.str(entry, "id").equals(view.selectedId));
            r.setInlineStyleProperty("animation-delay", (40 + 30 * Math.min(i, 8)) + "ms");
            list.appendChild(r);
        }
        AuiDom.childrenChanged(list);
    }

    private static boolean sameEntries(List<Element> existing, List<JsonObject> shown, long balance) {
        for (int i = 0; i < shown.size(); i++) {
            Element row = existing.get(i);
            JsonObject entry = shown.get(i);
            if (!ClientShop.str(entry, "id").equals(row.getAttribute("data-entry"))) return false;
            if (!state(entry, balance).name().equals(row.getAttribute("data-state"))) return false;
        }
        return true;
    }

    /** One goods row: icon, name (×count), a sub-line, and the price; the chosen one lifted as paper. */
    private static Element row(Document document, JsonObject entry, long balance, boolean chosen) {
        State state = state(entry, balance);
        Element row = AuiDom.create(document, "div", "shop-row aisys-row-in");
        row.setAttribute("data-entry", ClientShop.str(entry, "id"));
        row.setAttribute("data-state", state.name());
        String icon = ClientShop.str(entry, "icon");
        if (!icon.isBlank()) {
            Element iconBox = AuiDom.create(document, "span", "row-icon-box");
            Element image = AuiDom.create(document, "item-icon", null);
            image.setAttribute("src", icon);
            iconBox.appendChild(image);
            row.appendChild(iconBox);
        }
        Element copy = AuiDom.create(document, "div", "row-copy");
        Element name = AuiDom.create(document, "span", "row-name");
        name.setTextContent(displayName(entry));
        if (state == State.LOCKED) name.setInlineStyleProperty("color", "var(--ink-soft)");
        copy.appendChild(name);
        Element sub = AuiDom.create(document, "span", "row-sub");
        sub.setTextContent(rowSub(entry, state, balance));
        if (state == State.LOCKED) sub.setInlineStyleProperty("color", "var(--sky-ink)");
        if (state == State.SHORT) sub.setInlineStyleProperty("color", "var(--error)");
        copy.appendChild(sub);
        row.appendChild(copy);
        Element price = AuiDom.create(document, "span", "row-price");
        price.appendChild(coin(document));
        Element amount = AuiDom.create(document, "span", null);
        amount.setTextContent(Long.toString(ClientShop.num(entry, "price", 0)));
        price.appendChild(amount);
        if (state == State.SHORT) price.setInlineStyleProperty("color", "var(--error)");
        if (state == State.SOLD_OUT || state == State.LOCKED) price.setInlineStyleProperty("color", "var(--aisys-ink-muted)");
        row.appendChild(price);
        paintRowSelection(row, state, chosen);
        return row;
    }

    private static void paintRowSelection(Element row, State state, boolean chosen) {
        // Chosen: lifted paper with the amber edge. Locked: dashed, as the goals page does it.
        row.setInlineStyleProperty("background", chosen ? "var(--paper)" : "transparent");
        row.setInlineStyleProperty("box-shadow", chosen ? "var(--aisys-shadow-sm)" : "none");
        if (state == State.LOCKED) {
            row.setInlineStyleProperty("border", "1px dashed var(--line)");
            row.setInlineStyleProperty("border-left", "3px " + (chosen ? "solid var(--amber)" : "dashed var(--line)"));
        } else {
            row.setInlineStyleProperty("border", "1px solid transparent");
            row.setInlineStyleProperty("border-left", "3px solid " + (chosen ? "var(--amber)" : "transparent"));
        }
        row.setAttribute("aria-selected", Boolean.toString(chosen));
        AuiDom.touch(row);
    }

    /** The entry's name with its stack size for single-item entries ("面包 ×16"). */
    static String displayName(JsonObject entry) {
        long count = ClientShop.num(entry, "count", 1);
        return ClientShop.entryName(entry) + ("item".equals(ClientShop.str(entry, "type")) && count > 1 ? " ×" + count : "");
    }

    /** The row's second line: why it cannot be bought now, else its category and any limit. */
    static String rowSub(JsonObject entry, State state, long balance) {
        if (state == State.LOCKED) return t("minesystem.shop.locked", lockText(entry));
        String category = categoryLabel(entry);
        String meta = metaText(entry, state, balance);
        if (meta.isEmpty()) return category;
        return category.isEmpty() ? meta : category + " · " + meta;
    }

    static String categoryLabel(JsonObject entry) {
        String id = categoryOf(entry);
        for (JsonElement element : ClientShop.categories()) {
            JsonObject category = element.getAsJsonObject();
            if (ClientShop.str(category, "id").equals(id)) return ClientShop.labelOf(category, "label", "labelKey", id);
        }
        return t("minesystem.shop.other");
    }

    private static Element coin(Document document) {
        Element coin = AuiDom.create(document, "span", "coin");
        coin.setInnerHTML("<svg class=\"coin-star\" viewBox=\"0 0 16 16\"><path d=\"M8 1.5l1.6 4.9L14.5 8l-4.9 1.6L8 14.5l-1.6-4.9L1.5 8l4.9-1.6z\" fill=\"#FCF3DC\"/></svg>");
        return coin;
    }

    /** "积分来自她发布的任务：小任务 20、中任务 60…", from the server's tiers. */
    static void renderEarnNote(Document document) {
        Element note = AuiDom.byId(document, "earnNote");
        if (note == null) return;
        String tiers = earnTiers(ClientShop.tiers());
        note.setTextContent(tiers.isEmpty() ? "" : t("minesystem.shop.earnNote", tiers));
        note.setInlineStyleProperty("display", tiers.isEmpty() ? "none" : "block");
    }

    static String earnTiers(JsonArray tiers) {
        List<String> parts = new ArrayList<>();
        for (JsonElement element : tiers) {
            JsonObject tier = element.getAsJsonObject();
            parts.add(ClientShop.tierLabel(tier) + " " + ClientShop.num(tier, "points", 0));
        }
        return String.join(t("minesystem.shop.listSeparator"), parts);
    }

    /** The right-hand paper: the chosen entry, her line about it, what a kit holds, and the exchange. */
    static void renderDetail(Document document, View view) {
        JsonObject entry = view.selectedId.isBlank() ? null : ClientShop.entry(view.selectedId);
        Element empty = AuiDom.byId(document, "detailEmpty");
        Element body = AuiDom.byId(document, "detailBody");
        show(body, entry != null);
        if (empty != null) {
            empty.setTextContent(entry == null ? t(ClientShop.available() ? "minesystem.shop.pick"
                    : "minesystem.shop.unavailable") : "");
            empty.setInlineStyleProperty("display", entry == null ? "block" : "none");
        }
        if (entry == null) return;
        long balance = ClientShop.balance();
        State state = state(entry, balance);
        Element icon = AuiDom.byId(document, "detailIcon");
        if (icon != null) icon.setAttribute("src", ClientShop.str(entry, "icon"));
        AuiDom.setText(AuiDom.byId(document, "detailName"), displayName(entry));
        AuiDom.setText(AuiDom.byId(document, "detailPrice"), Long.toString(ClientShop.num(entry, "price", 0)));
        AuiDom.setText(AuiDom.byId(document, "detailUnit"), ClientShop.currencyUnit());

        Element tags = AuiDom.byId(document, "detailTags");
        if (tags != null) {
            tags.setTextContent("");
            for (String tag : detailTags(entry, state, balance)) {
                Element chip = AuiDom.create(document, "span", "detail-tag");
                chip.setTextContent(tag);
                tags.appendChild(chip);
            }
            AuiDom.childrenChanged(tags);
        }

        String line = ClientShop.entryLine(entry);
        String description = ClientShop.entryDescription(entry);
        AuiDom.setText(AuiDom.byId(document, "quoteLabel"), t("minesystem.shop.quote"));
        AuiDom.setText(AuiDom.byId(document, "detailLine"), line);
        show(AuiDom.byId(document, "detailQuote"), !line.isBlank());
        // The description is shown on its own only when it is not already standing in for her line.
        boolean ownDescription = !description.isBlank() && !description.equals(line);
        Element desc = AuiDom.byId(document, "detailDesc");
        AuiDom.setText(desc, ownDescription ? description : "");
        if (desc != null) desc.setInlineStyleProperty("display", ownDescription ? "block" : "none");

        JsonArray contents = ClientShop.contents(entry);
        AuiDom.setText(AuiDom.byId(document, "contentsLabel"), t("minesystem.shop.contents"));
        Element list = AuiDom.byId(document, "detailContents");
        if (list != null) {
            list.setTextContent("");
            for (JsonElement element : contents) {
                JsonObject item = element.getAsJsonObject();
                Element chip = AuiDom.create(document, "span", "content-item");
                Element image = AuiDom.create(document, "item-icon", null);
                image.setAttribute("src", ClientShop.str(item, "item"));
                chip.appendChild(image);
                Element name = AuiDom.create(document, "span", null);
                name.setTextContent(ClientShop.itemName(ClientShop.str(item, "item")) + " ×" + ClientShop.num(item, "count", 1));
                chip.appendChild(name);
                list.appendChild(chip);
            }
            AuiDom.childrenChanged(list);
        }
        show(AuiDom.byId(document, "detailContentsBox"), !contents.isEmpty());

        renderDetailSpecs(document, entry, state, balance);

        Element lock = AuiDom.byId(document, "detailLock");
        AuiDom.setText(lock, state == State.LOCKED ? t("minesystem.shop.locked", lockText(entry)) : "");
        if (lock != null) lock.setInlineStyleProperty("display", state == State.LOCKED ? "block" : "none");

        int max = Math.max(1, maxQuantity(entry, balance));
        view.quantity = Math.max(1, Math.min(view.quantity, max));
        long total = ClientShop.num(entry, "price", 0) * view.quantity;
        AuiDom.setText(AuiDom.byId(document, "quantityLabel"), t("minesystem.shop.quantity"));
        AuiDom.setText(AuiDom.byId(document, "quantity"), Integer.toString(view.quantity));
        AuiDom.setText(AuiDom.byId(document, "totalLabel"), t("minesystem.shop.total"));
        AuiDom.setText(AuiDom.byId(document, "total"), Long.toString(total));
        AuiDom.setText(AuiDom.byId(document, "afterLabel"), t("minesystem.shop.after"));
        Element after = AuiDom.byId(document, "after");
        AuiDom.setText(after, Long.toString(balance - total));
        if (after != null) after.setInlineStyleProperty("color", balance - total < 0 ? "var(--error)" : "var(--ink)");
        AuiDom.setText(AuiDom.byId(document, "dropNote"), t("minesystem.shop.dropNote"));
        Element buy = AuiDom.byId(document, "buy");
        AuiDom.setText(buy, buyLabel(entry, state, balance, view.busy));
        boolean enabled = !view.busy && state == State.AVAILABLE;
        if (buy != null) {
            if (enabled) buy.removeAttribute("disabled");
            else buy.setAttribute("disabled", "true");
            buy.setInlineStyleProperty("background", enabled ? "var(--amber)" : "var(--silver)");
            buy.setInlineStyleProperty("border-color", enabled ? "var(--amber)" : "var(--line)");
            buy.setInlineStyleProperty("color", enabled ? "#2F2B33" : "var(--ink-soft)");
            buy.setInlineStyleProperty("letter-spacing", state == State.AVAILABLE ? "0.2em" : "0.02em");
            AuiDom.touch(buy);
        }
    }

    private static void renderDetailSpecs(Document document, JsonObject entry, State state, long balance) {
        Element specs = AuiDom.byId(document, "detailSpecs");
        if (specs == null) return;
        specs.setTextContent("");
        long count = Math.max(1, ClientShop.num(entry, "count", 1));
        long price = ClientShop.num(entry, "price", 0);
        int maxQty = state == State.AVAILABLE ? maxQuantity(entry, balance) : 0;
        String qtyRange = maxQty > 0 ? "1–" + maxQty : "0";
        specs.appendChild(specCard(document, categoryLabel(entry), "×" + count));
        specs.appendChild(specCard(document, ClientShop.currencyName(), price + " " + ClientShop.currencyUnit()));
        specs.appendChild(specCard(document, t("minesystem.shop.quantity"), qtyRange));
        AuiDom.childrenChanged(specs);
    }

    private static Element specCard(Document document, String label, String value) {
        Element card = AuiDom.create(document, "div", "detail-spec");
        Element l = AuiDom.create(document, "span", "detail-spec-label");
        l.setTextContent(label);
        card.appendChild(l);
        Element v = AuiDom.create(document, "span", "detail-spec-value");
        v.setTextContent(value);
        card.appendChild(v);
        return card;
    }

    /** The tags under the name: category, then any limit. */
    static List<String> detailTags(JsonObject entry, State state, long balance) {
        List<String> tags = new ArrayList<>();
        tags.add(categoryLabel(entry));
        if (entry.has("limit")) tags.add(metaText(entry, State.AVAILABLE, balance));
        return tags;
    }

    /** What the action button says: 兑换, or why it cannot be pressed now. */
    static String buyLabel(JsonObject entry, State state, long balance, boolean busy) {
        if (busy) return t("minesystem.shop.buying");
        return switch (state) {
            case AVAILABLE -> t("minesystem.shop.buy");
            case SHORT -> t("minesystem.shop.buy.short", ClientShop.num(entry, "price", 0) - balance);
            case SOLD_OUT -> t("minesystem.shop.soldOut");
            case LOCKED -> t("minesystem.shop.buy.locked");
        };
    }

    // ---- ledger --------------------------------------------------------------

    /** One source of points in the ledger's summary: how many lines and their sum. */
    public record Sum(String kind, int count, long total) { }

    /** The log grouped by source, in a fixed order (tasks, goals and rewards, exchanges, refunds, admin). */
    public static List<Sum> sums(JsonArray log) {
        String[] order = {"quest", "reward", "buy", "refund", "admin"};
        int[] counts = new int[order.length];
        long[] totals = new long[order.length];
        for (JsonElement element : log) {
            JsonObject line = element.getAsJsonObject();
            String kind = ClientShop.str(line, "kind");
            int at = 1;
            for (int i = 0; i < order.length; i++) if (order[i].equals(kind)) at = i;
            counts[at]++;
            totals[at] += ClientShop.num(line, "delta", 0);
        }
        List<Sum> sums = new ArrayList<>();
        for (int i = 0; i < order.length; i++) if (counts[i] > 0) sums.add(new Sum(order[i], counts[i], totals[i]));
        return sums;
    }

    static String signed(long delta) {
        return (delta > 0 ? "+" : delta < 0 ? "−" : "") + Math.abs(delta);
    }

    static void renderLedger(Document document) {
        JsonArray log = ClientShop.log();
        AuiDom.setText(AuiDom.byId(document, "ledgerCount"), t("minesystem.shop.ledger.recent", log.size()));
        Element sumsBox = AuiDom.byId(document, "ledgerSums");
        if (sumsBox != null) {
            sumsBox.setTextContent("");
            for (Sum sum : sums(log)) {
                Element row = AuiDom.create(document, "div", "ledger-sum");
                Element mark = AuiDom.create(document, "span", "sum-mark");
                mark.setTextContent(sum.total() >= 0 ? "✦" : "◇");
                mark.setInlineStyleProperty("color", sum.total() >= 0 ? "var(--amber)" : "var(--sky-ink)");
                row.appendChild(mark);
                Element label = AuiDom.create(document, "span", "sum-label");
                label.setTextContent(t("minesystem.shop.ledger.sum." + sum.kind(), sum.count()));
                row.appendChild(label);
                Element value = AuiDom.create(document, "span", "sum-value");
                value.setTextContent(signed(sum.total()));
                value.setInlineStyleProperty("color", sum.total() >= 0 ? "var(--success)" : "var(--error)");
                row.appendChild(value);
                sumsBox.appendChild(row);
            }
            AuiDom.childrenChanged(sumsBox);
        }
        AuiDom.setText(AuiDom.byId(document, "ledgerNote"), t("minesystem.shop.ledger.note"));

        Element list = AuiDom.byId(document, "ledgerList");
        if (list == null) return;
        list.setTextContent("");
        if (log.isEmpty()) {
            Element empty = AuiDom.create(document, "div", "ledger-empty");
            empty.setTextContent(t("minesystem.shop.ledger.empty"));
            list.appendChild(empty);
        } else if (log.size() > 1) {
            list.appendChild(AuiDom.create(document, "div", "ledger-rail"));
        }
        long now = System.currentTimeMillis();
        boolean first = true;
        int index = 0;
        for (JsonElement element : log) {
            JsonObject line = element.getAsJsonObject();
            long delta = ClientShop.num(line, "delta", 0);
            Element row = AuiDom.create(document, "div", "ledger-line aisys-row-in");
            row.setInlineStyleProperty("animation-delay", (40 + 30 * Math.min(index, 8)) + "ms");
            index++;
            Element mark = AuiDom.create(document, "span", "ledger-mark");
            // Income an amber four-pointed star, spending a pale blue one, as the quest page's steps.
            mark.setInnerHTML("<svg viewBox=\"0 0 16 16\"><path d=\"M8 0l2.2 5.8L16 8l-5.8 2.2L8 16l-2.2-5.8L0 8l5.8-2.2z\" fill=\""
                    + (delta > 0 ? "#D9A441" : "#8FB0DA") + "\"/></svg>");
            row.appendChild(mark);
            Element copy = AuiDom.create(document, "div", "ledger-copy");
            Element what = AuiDom.create(document, "div", null);
            what.setTextContent(ledgerLabel(line));
            copy.appendChild(what);
            Element when = AuiDom.create(document, "div", "ledger-when");
            when.setTextContent(ago(now, ClientShop.num(line, "at", now)));
            copy.appendChild(when);
            row.appendChild(copy);
            Element d = AuiDom.create(document, "span", "ledger-delta");
            d.setTextContent(signed(delta));
            d.setInlineStyleProperty("color", delta > 0 ? "var(--success)" : "var(--error)");
            row.appendChild(d);
            // The newest line is lifted, as the newest step on the quest page.
            if (first) {
                row.setInlineStyleProperty("background", "var(--silver)");
                row.setInlineStyleProperty("border-color", "var(--line)");
            }
            first = false;
            list.appendChild(row);
        }
        AuiDom.childrenChanged(list);
    }

    static String lockText(JsonObject entry) {
        List<String> goals = new ArrayList<>();
        for (JsonElement goal : entry.getAsJsonArray("lockedBy")) goals.add(goal.getAsString());
        return String.join(t("minesystem.shop.listSeparator"), goals);
    }

    static String metaText(JsonObject entry, State state, long balance) {
        if (state == State.SOLD_OUT) return t("minesystem.shop.soldOut");
        if (state == State.SHORT) return t("minesystem.shop.short", ClientShop.num(entry, "price", 0) - balance);
        if (!entry.has("limit")) return "";
        String per = ClientShop.str(entry, "per");
        String key = "day".equals(per) ? "minesystem.shop.limit.day"
                : "realday".equals(per) ? "minesystem.shop.limit.realday" : "minesystem.shop.limit";
        return t(key, ClientShop.num(entry, "limit", 0), ClientShop.num(entry, "bought", 0));
    }

    /** One history line in words: "完成任务「…」", "兑换 面包 ×2", "管理员调整". */
    public static String ledgerLabel(JsonObject line) {
        String kind = ClientShop.str(line, "kind");
        String label = ClientShop.str(line, "label");
        return switch (kind) {
            case "quest" -> t("minesystem.shop.ledger.quest", label);
            case "buy" -> t("minesystem.shop.ledger.buy", entryLabel(label));
            case "refund" -> t("minesystem.shop.ledger.refund", entryLabel(label));
            case "admin" -> t("minesystem.shop.ledger.admin");
            default -> label.isBlank() ? t("minesystem.shop.ledger.rewardPlain") : t("minesystem.shop.ledger.reward", label);
        };
    }

    /** "bread_16 ×2" from the server becomes the entry's name with the multiplier. */
    static String entryLabel(String label) {
        String id = label;
        String suffix = "";
        int times = label.indexOf(" ×");
        if (times > 0) {
            id = label.substring(0, times);
            suffix = label.substring(times);
        }
        JsonObject entry = ClientShop.entry(id);
        return (entry == null ? id : ClientShop.entryName(entry)) + suffix;
    }

    static String ago(long now, long at) {
        long minutes = Math.max(0, now - at) / 60_000L;
        if (minutes < 1) return t("minesystem.shop.time.now");
        if (minutes < 60) return t("minesystem.shop.time.minutes", minutes);
        if (minutes < 60 * 24) return t("minesystem.shop.time.hours", minutes / 60);
        return t("minesystem.shop.time.days", minutes / (60 * 24));
    }

    public static String t(String key, Object... args) {
        return ReceiptText.t(key, args);
    }
}
