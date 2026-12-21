package com.buddyapps.jepubvocab;

import android.content.Context;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Standalone regression tests for tokenizer segmentation, deinflection,
 * colloquial contractions, positivity/POS boundaries, kyūjitai folding,
 * emphatic elongation and digit normalization. Compile/run with
 * tests/run-tests.sh; no test code ships under java/.
 */
public final class TokenizerRegressionTest {

    private static int passed;

    private TokenizerRegressionTest() { }

    public static void main(String[] args) {
        Tokenizer.ensureReady(new Context());

        try {
            testDirectWords();
            testInflectionSteps();
            testContractions();
            testContractionTableAndCosts();
            testPosBoundaries();
            testKyujitaiFolding();
            testEmphaticElongation();
            testDigits();
            testParticlePrefixBoundaries();
        } catch (Throwable t) {
            System.err.println("FAILED after " + passed + " checks");
            t.printStackTrace(System.err);
            System.exit(1);
        }
        System.out.println("TokenizerRegressionTest: " + passed + " checks passed");
    }

    private static List<String> tokenize(String text) {
        final List<String> out = new ArrayList<String>();
        Tokenizer.tokenize(text, new Tokenizer.TokenConsumer() {
            @Override public void onToken(String word, int startOffset) {
                out.add(word);
            }
        });
        return out;
    }

    private static void expectTokens(String text, String... expected) {
        List<String> actual = tokenize(text);
        List<String> want = Arrays.asList(expected);
        if (!actual.equals(want)) {
            throw new AssertionError("tokenize(" + text + ") = " + actual + ", expected " + want);
        }
        passed++;
    }

    private static void expectTrue(String label, boolean value) {
        if (!value) throw new AssertionError(label);
        passed++;
    }

    private static void testDirectWords() {
        expectTokens("図書館", "図書館");
        expectTokens("日本語", "日本語");
        expectTokens("猫が魚を食べた", "猫", "魚", "食べる");
        expectTokens("東京", "東京");
        expectTokens("学校へ行く", "学校", "行く");
    }

    private static void testInflectionSteps() {
        expectTokens("食べる", "食べる");
        expectTokens("食べた", "食べる");
        expectTokens("食べなかった", "食べる");
        expectTokens("食べさせられた", "食べる");
        expectTokens("書かなかった", "書く");
        expectTokens("書かせられた", "書く");

        JMDict.InflectHit one = JMDict.bestInflection("食べた");
        JMDict.InflectHit two = JMDict.bestInflection("食べなかった");
        JMDict.InflectHit three = JMDict.bestInflection("食べさせられた");
        expectTrue("1-step inflection", one != null && "食べる".equals(one.lemma) && one.steps == 1);
        expectTrue("2-step inflection", two != null && "食べる".equals(two.lemma) && two.steps == 2);
        expectTrue("3-step inflection", three != null && "食べる".equals(three.lemma) && three.steps == 3);
    }

    private static void testContractions() {
        // Each listed CONT_SUFFIX -> CONT_EXPAND mapping, exercised by a real word.
        expectTokens("やっちまった", "やる");   // ちまった -> てしまった
        expectTokens("飲んじまった", "飲む");   // じまった -> でしまった
        expectTokens("やっちまう", "やる");     // ちまう -> てしまう
        expectTokens("飲んじまう", "飲む");     // じまう -> でしまう
        expectTokens("食べてた", "食べる");     // てた -> ていた
        expectTokens("飲んでた", "飲む");       // でた -> でいた
        expectTokens("食べてる", "食べる");     // てる -> ている
        expectTokens("飲んでる", "飲む");       // でる -> でいる
        expectTokens("食べとる", "食べる");     // とる -> ておる
        expectTokens("飲んどる", "飲む");       // どる -> でおる
        expectTokens("食べてっ", "食べる");     // てっ -> てい
        expectTokens("飲んでっ", "飲む");       // でっ -> でい
        expectTokens("食べてぇ", "食べる");     // てぇ -> たい
        expectTokens("飲んでぇ", "飲む");       // でぇ -> だい
        expectTokens("行かねえ", "行く");       // ねえ -> ない
        expectTokens("行かねぇ", "行く");       // ねぇ -> ない
        expectTokens("行かなくちゃ", "行く");   // なくちゃ -> なくては (chained)
        expectTokens("行かなきゃ", "行く");     // なきゃ -> なければ
        expectTokens("行かなきゃあ", "行く");   // なきゃあ -> なければ
        expectTokens("死んじゃう", "死ぬ");     // じゃう -> でしまう
        expectTokens("やっちゃう", "やる");     // ちゃう -> てしまう
        expectTokens("行っとく", "行く");       // っとく -> っておく
        expectTokens("行かなくては", "行く");   // direct existing なくては -> ない
    }

    private static void testContractionTableAndCosts() throws Exception {
        Field sf = Tokenizer.class.getDeclaredField("CONT_SUFFIX");
        Field ef = Tokenizer.class.getDeclaredField("CONT_EXPAND");
        sf.setAccessible(true);
        ef.setAccessible(true);
        String[] suffix = (String[]) sf.get(null);
        String[] expand = (String[]) ef.get(null);
        expectTrue("CONT table aligned", suffix.length == expand.length);
        for (int i = 1; i < suffix.length; i++) {
            int prev = suffix[i - 1].length();
            int cur = suffix[i].length();
            expectTrue("CONT_SUFFIX sorted longest first at " + i,
                    prev > cur || (prev == cur && suffix[i - 1].compareTo(suffix[i]) <= 0));
        }
        String[][] required = {
                {"ちまった", "てしまった"}, {"じまった", "でしまった"},
                {"ちまう", "てしまう"}, {"じまう", "でしまう"},
                {"てた", "ていた"}, {"でた", "でいた"},
                {"てる", "ている"}, {"でる", "でいる"},
                {"とる", "ておる"}, {"どる", "でおる"},
                {"てっ", "てい"}, {"でっ", "でい"},
                {"てぇ", "たい"}, {"でぇ", "だい"},
                {"ねえ", "ない"}, {"ねぇ", "ない"},
                {"なくちゃ", "なくては"}, {"なきゃ", "なければ"},
                {"なきゃあ", "なければ"}, {"じゃう", "でしまう"},
                {"ちゃう", "てしまう"}, {"っとく", "っておく"},
                {"なくては", "ない"}
        };
        for (String[] pair : required) {
            boolean found = false;
            for (int i = 0; i < suffix.length; i++) {
                if (pair[0].equals(suffix[i]) && pair[1].equals(expand[i])) {
                    found = true;
                    break;
                }
            }
            expectTrue("CONT mapping " + pair[0] + " -> " + pair[1], found);
        }
        expectDouble("INFLECT_BASE_COST", 0.9);
        expectDouble("INFLECT_STEP_COST", 0.4);
        expectDouble("CONTRACTION_COST", 1.4);
    }

    private static void expectDouble(String fieldName, double expected) throws Exception {
        Field f = Tokenizer.class.getDeclaredField(fieldName);
        f.setAccessible(true);
        double actual = f.getDouble(null);
        expectTrue(fieldName + " = " + actual + ", expected " + expected,
                Math.abs(actual - expected) < 1e-9);
    }

    private static void testPosBoundaries() {
        expectTokens("木の下で", "木", "下");
        expectTokens("彼は本を読んだ", "本", "読む");
        expectTokens("この本", "本");
        expectTokens("私は猫を飼っている", "猫", "飼う");
        expectTokens("食べてから", "食べる");
    }

    private static void testKyujitaiFolding() {
        // Direct kyūjitai lookup folds for the trie but keeps the original surface.
        expectTokens("學問", "學問");
        expectTokens("體驗", "體驗");
        expectTokens("國語", "國語");
        // Inflected kyūjitai surfaces resolve to standard JMdict lemmas.
        expectTokens("學んだ", "学ぶ");
        expectTokens("學ばなかった", "学ぶ");
        expectTokens("來た", "来る");
        expectTokens("變わった", "変わる");
        expectTokens("發った", "発つ");
        expectTokens("學んじゃった", "学ぶ");
    }

    private static void testEmphaticElongation() {
        expectTokens("すごーい", "すごい");
        expectTokens("やっばっっ", "やばい");
        expectTokens("かわいー", "かわいい");
        expectTokens("すごっっ", "すごい");
    }

    private static void testDigits() {
        expectTokens("2本の", "２本");
        expectTokens("1週間の間", "１週間", "間");
        expectTokens("２本の", "２本");
        expectTokens("１週間の間", "１週間", "間");
        expectTokens("2週間の間", "２週間", "間");
    }
    /**
     * Runs tokenization with the output STOP filter temporarily cleared so
     * tests can inspect the winning segmentation (including words like こと
     * that are deliberately filtered from vocabulary output).
     */
    private static List<String> tokenizeRevealingStop(String text) throws Exception {
        Field f = Tokenizer.class.getDeclaredField("STOP");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        Set<String> stop = (Set<String>) f.get(null);
        Set<String> saved = new HashSet<String>(stop);
        stop.clear();
        try {
            return tokenize(text);
        } finally {
            stop.clear();
            stop.addAll(saved);
        }
    }

    private static void testParticlePrefixBoundaries() throws Exception {
        String sentence = "それなりにわたしのこと助けてはくれたじゃない";
        List<String> toks = tokenize(sentence);
        expectTrue("no にわたし merge in " + toks, !toks.contains("にわたし"));
        expectTrue("それなりに survives in " + toks,
                toks.contains("それなりに") || toks.contains("それなり"));
        expectTrue("わたし survives in " + toks, toks.contains("わたし"));
        expectTrue("助ける survives in " + toks, toks.contains("助ける"));
        expectTrue("こと is segmented in " + sentence,
                tokenizeRevealingStop(sentence).contains("こと"));

        // Common adverbs/conjunctions ending in a particle kana stay whole.
        String[] singleTokens = {
                "ちなみに", "たまに", "すぐに", "いっしょに",
                "たしかに", "べつに", "ほんとに",
                // Common particle-initial words must not split at the lower base cost.
                "はいる", "である", "となる", "とする"
        };
        for (String w : singleTokens) expectTokens(w, w);
        expectTokens("助けて", "助ける");
        expectTrue("なに is segmented", tokenizeRevealingStop("なに").contains("なに"));

        // Rare particle-prefixed dictionary words split into particle + word.
        expectTokens("部屋のとびら", "部屋", "とびら");
        expectTokens("机のなか", "机", "なか");
        expectTokens("わたしとひと", "わたし", "ひと");
        expectTokens("これもとき");
        expectTrue("もとき does not merge",
                !tokenizeRevealingStop("これもとき").contains("もとき"));
        expectTokens("ここでまえ", "まえ");

        // Existing phrase penalties stay in effect.
        expectTokens("本の", "本");
        expectTokens("間の間", "間", "間");
        expectTrue("ものを does not merge", !tokenize("ものを").contains("ものを"));
    }

}
