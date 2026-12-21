package com.buddyapps.jepubvocab;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * Standalone regression tests for EPUB ruby extraction: group ruby,
 * mono-ruby with multiple <rb>/<rt> pairs, interleaved bases, <rp> stripping,
 * duplicate-key first-wins behavior and punctuation/length filtering.
 */
public final class RubyRegressionTest {

    private static int passed;

    private RubyRegressionTest() { }

    private static void expectRuby(String label, String html, Map<String, String> expected)
            throws Exception {
        Class<?> library = Class.forName("com.buddyapps.jepubvocab.Library");
        Method m = library.getDeclaredMethod("collectRuby", String.class, Map.class);
        m.setAccessible(true);
        HashMap<String, String> out = new HashMap<String, String>();
        m.invoke(null, html, out);
        if (!out.equals(expected)) {
            throw new AssertionError(label + ": got " + out + ", expected " + expected);
        }
        passed++;
    }

    private static Map<String, String> map(String... kv) {
        HashMap<String, String> m = new HashMap<String, String>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    public static void main(String[] args) {
        try {
            expectRuby("group ruby",
                    "<ruby>東京<rt>とうきょう</rt></ruby>",
                    map("東京", "とうきょう"));
            expectRuby("mono ruby with rp",
                    "<p><ruby>東<rp>(</rp><rt>とう</rt><rp>)</rp></ruby>京</p>",
                    map("東", "とう"));
            expectRuby("multi rb rt",
                    "<ruby><rb>東</rb><rp>(</rp><rt>とう</rt><rp>)</rp>"
                            + "<rb>京</rb><rp>(</rp><rt>きょう</rt><rp>)</rp></ruby>",
                    map("東", "とう", "京", "きょう"));
            expectRuby("interleaved bases",
                    "<ruby>東<rt>とう</rt>京<rt>きょう</rt></ruby>",
                    map("東", "とう", "京", "きょう"));
            expectRuby("duplicate keys first wins",
                    "<ruby>東京<rt>とうきょう</rt></ruby>"
                            + "<ruby>東京<rt>とうけい</rt></ruby>",
                    map("東京", "とうきょう"));
            expectRuby("duplicate inside one ruby first wins",
                    "<ruby>東京<rt>とうきょう</rt>東京<rt>とうけい</rt></ruby>",
                    map("東京", "とうきょう"));
            expectRuby("ignore punctuation-only and empty",
                    "<ruby>。、<rt>てん</rt></ruby>"
                            + "<ruby>東<rt>。</rt></ruby>"
                            + "<ruby><rt>から</rt></ruby>"
                            + "<ruby>あ<rt>い</rt></ruby>",
                    map("あ", "い"));
            expectRuby("ignore base longer than 24",
                    "<ruby>あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほ"
                            + "<rt>ながい</rt></ruby>",
                    map());
            expectRuby("nested inline markup in base and reading",
                    "<ruby><b>東</b>京<rt><span>とう</span>きょう</rt></ruby>",
                    map("東京", "とうきょう"));
            expectRuby("rtc is not rt",
                    "<ruby><rtc>東京</rtc><rt>とうきょう</rt></ruby>",
                    map("東京", "とうきょう"));
        } catch (Throwable t) {
            System.err.println("FAILED after " + passed + " checks");
            t.printStackTrace(System.err);
            System.exit(1);
        }
        System.out.println("RubyRegressionTest: " + passed + " checks passed");
    }
}
