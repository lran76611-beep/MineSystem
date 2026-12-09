package com.minesystem.avatar;

import com.minesystem.voice.ReplySpeech;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Field report 0.15.169: in read-aloud mode the subtitle's "n / total" counted the subtitle's own
 * pages, not the clips the voice speaks - "the total shown is usually fewer than the number of voice
 * clips". A page can be three clips (the voice cuts at 16 characters, the strip shows 30), and every
 * clip of that page reused the page's number, so the numerator froze as well.
 */
class HudSpeechSubtitleCountTest {
    /** Two subtitle pages by the strip's 30-char splitter, three clips by the voice's (16 characters, not 30). */
    private static final String PUNCTUATED = "先把木头砍好，然后把工作台做出来，再去做木镐，最后下矿洞挖铁，回来的时候记得带上火把。";
    /** One page, two clips: the voice ends a clip on the ellipsis, the strip's terminator list has none. */
    private static final String ELLIPSIS = "我明白了你的意思…那我们先走。";
    /** The reporter's own wording: one page by the strip's rule, two clips by the voice's. */
    private static final String REPORTED = "我们先去砍点木头，然后把工作台做出来，最后再一起下矿洞。";

    @Test
    void everySpokenClipIsItsOwnSubtitleLineAndTheTotalIsTheClipCount() {
        for (boolean streamCharByChar : new boolean[]{false, true}) {
            for (String text : new String[]{PUNCTUATED, ELLIPSIS, REPORTED}) {
                List<String> clips = ReplySpeech.splitSentences(text);
                assertTrue(clips.size() >= 2, "the voice speaks this reply in more clips than one: " + clips);
                HudSentenceTimeline timeline = new HudSentenceTimeline();
                timeline.begin(41L, true);
                if (streamCharByChar) {
                    for (int offset = 0; offset < text.length(); ) {
                        int cp = text.codePointAt(offset);
                        int next = offset + Character.charCount(cp);
                        timeline.append(text.substring(offset, next), 0L, 8, 0L);
                        offset = next;
                    }
                } else {
                    timeline.append(text, 0L, 8, 0L);
                }
                timeline.end(1L, 8, 0L);
                List<Integer> indices = new ArrayList<>();
                for (int i = 0; i < clips.size(); i++) {
                    String clip = clips.get(i);
                    timeline.speechSentence(clip);
                    HudSentenceTimeline.Line line = timeline.current();
                    assertNotNull(line, "clip " + (i + 1) + " is on screen: " + clip);
                    assertEquals(clip.strip(), line.text(), "one subtitle line per spoken clip: " + clips);
                    indices.add(line.index());
                    assertEquals(clips.size(), line.index() + 1 + timeline.queuedCount(),
                            "the total counts every clip of the reply at clip " + (i + 1) + " of " + clips.size()
                                    + " (" + text + ", streamed=" + streamCharByChar + "): " + clips);
                    timeline.speechSentenceEnd(clip, 100L + i, 8, 0L);
                }
                for (int i = 0; i < indices.size(); i++) {
                    assertEquals(i, indices.get(i), "clip " + (i + 1) + " has its own increasing number: " + indices);
                }
                assertNotNull(timeline.current(), "the last clip stays on screen until the next one starts");
            }
        }
    }

    @Test
    void textOnlySubtitlesKeepTheirPageCountingAndPages() {
        for (String onePage : new String[]{REPORTED, ELLIPSIS}) {
            HudSentenceTimeline timeline = new HudSentenceTimeline();
            timeline.begin(42L, false);
            timeline.append(onePage, 0L, 8, 0L);
            timeline.end(1L, 8, 0L);
            assertNotNull(timeline.current(), "text-only subtitles show the page at once");
            assertEquals(onePage, timeline.current().text(), "the strip's own splitter still makes one page here");
            assertEquals(0, timeline.queuedCount(), "and nothing is left waiting");
            assertEquals("", HudLayout.sentenceCount(timeline.current().index(), timeline.queuedCount(),
                    timeline.streaming()), "a finished one-page reply shows no count");
        }

        HudSentenceTimeline twoPage = new HudSentenceTimeline();
        twoPage.begin(43L, false);
        twoPage.append(PUNCTUATED, 0L, 8, 0L);
        twoPage.end(1L, 8, 0L);
        assertNotNull(twoPage.current());
        assertEquals("先把木头砍好，然后把工作台做出来，再去做木镐，", twoPage.current().text(),
                "the 30-codepoint splitter keeps its two even pages rather than the three voice clips");
        assertEquals(1, twoPage.queuedCount());
        assertEquals("1 / 2", HudLayout.sentenceCount(twoPage.current().index(), twoPage.queuedCount(),
                twoPage.streaming()));
    }
}
