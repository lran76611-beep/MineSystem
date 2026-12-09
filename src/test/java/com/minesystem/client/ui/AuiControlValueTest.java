package com.minesystem.client.ui;

import com.sighs.apricityui.element.Input;
import com.sighs.apricityui.init.Document;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AuiControlValueTest {
    private static class ProbeInput extends Input {
        int resets;
        ProbeInput(Document document) { super(document); }
        void seed(int start, int end) {
            selectionStart = start;
            selectionEnd = end;
            cursor = end;
        }
        @Override public void setSelectionRange(int start, int end) {
            resets++;
            seed(start, end);
        }
    }

    @Test void initialFormFillDoesNotMeasureScrollForAnAlreadyZeroCaret() {
        Document document = new Document("test/control-value.html", false);
        try {
            ProbeInput input = new ProbeInput(document);
            AuiDom.setControlValue(input, "8");
            assertEquals("8", input.getValue());
            assertEquals(0, input.resets);
            AuiDom.setControlValue(input, null);
            assertEquals("", input.getValue());
            assertEquals(0, input.resets);
        } finally { document.disposeLifecycle(); }
    }

    @Test void shorteningStillResetsTheRawCursorAndBackwardSelection() {
        Document document = new Document("test/control-value-selection.html", false);
        try {
            ProbeInput input = new ProbeInput(document);
            input.setValue("abcdef");
            input.seed(6, 6);
            AuiDom.setControlValue(input, "");
            assertEquals(1, input.resets);
            assertEquals(0, input.getCursor());
            input.setValue("abcdef");
            input.seed(6, 0);
            AuiDom.setControlValue(input, "");
            assertEquals(2, input.resets, "inspect selection before getters hide it after shortening");
            assertEquals(0, input.getSelectionStart());
        } finally { document.disposeLifecycle(); }
    }
}
