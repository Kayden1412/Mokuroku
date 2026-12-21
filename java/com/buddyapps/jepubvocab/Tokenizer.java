package com.buddyapps.jepubvocab;

import android.content.Context;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rank-scored, POS-aware beam tokenizer over a compact flat-array trie of
 * JMdict and Jiten frequency words, with stem-gated deinflection, colloquial
 * contraction expansion and furigana hints. Contiguous Japanese runs are
 * segmented globally rather than greedily, so punctuation, quotes and middle
 * dots remain hard boundaries and conjugated words collapse to base lemmas.
 */
final class Tokenizer {

    interface TokenConsumer {
        void onToken(String word, int startOffset);
    }

    private static final byte FLAG_WORD = 1;
    private static final byte FLAG_STEM = 2;

    // Coarse POS classes stored in dict.bin. Must match gen_dict_bin.py.
    private static final byte POS_UNKNOWN = 0;
    private static final byte POS_NOUN = 1;
    private static final byte POS_VERB = 2;
    private static final byte POS_ADJ = 3;
    private static final byte POS_PARTICLE = 4;
    private static final byte POS_AUX = 5;
    private static final byte POS_ADVERB = 6;
    private static final byte POS_CONJ = 7;
    private static final byte POS_PRONOUN = 8;
    private static final byte POS_AFFIX = 9;
    private static final byte POS_INTERJ = 10;
    private static final byte POS_NUM = 11;
    private static final byte POS_EXPR = 12;
    private static final int POS_CLASSES = 13;
    private static final int BOS = POS_CLASSES;
    private static final int STATES = POS_CLASSES + 1;

    // Fallback for words without a Jiten rank (full list peaks around 412k).
    private static final int DEFAULT_RANK = 413000;
    // Extra cost for entries the frequency list does not cover at all. Without
    // it the full JMdict lets obscure homographs (はたもと "旗本", ひとりが
    // "garden tiger moth") beat the correct particle + common-word split.
    private static final double UNRANKED_PENALTY = 6.0;
    // A dictionary word that is really a phrase (本の "mere" inside 2本の,
    // 間の間 inside 1週間の間, ものを inside 大きなものを持っていた) or a
    // multi-word JMdict expression (のあまり, 間ずっと, 手を伸ばす) should
    // lose to its split into ordinary words + particles, while still serving
    // as a fallback when no split exists.
    private static final double PHRASE_PENALTY = 18.0;
    private static final int PHRASE_RANK = 15000;
    private static final double PARTICLE_PREFIX_PENALTY = 5.0;
    private static final int PARTICLE_PREFIX_RANK = 15000;
    private static final int PARTICLE_PREFIX_REMAINDER_RANK = 10000;
    private static final double EXPR_PENALTY = 18.0;
    private static final int MAX_WORD_LEN = 16;
    private static final int MAX_KANJI_FALLBACK = 8;
    private static final int MAX_INFLECT_CACHE = 32768;

    private static final double BASE_WORD_COST = 2.3;
    private static final double UNK_KANJI_BASE = 22.0;
    private static final double UNK_KANJI_STEP = 6.0;
    private static final double UNK_KATA_BASE = 20.0;
    private static final double UNK_KATA_STEP = 2.0;
    private static final double UNK_CHAR_COST = 24.0;
    private static final double INFLECT_BASE_COST = 0.9;
    private static final double INFLECT_STEP_COST = 0.4;
    private static final double CONTRACTION_COST = 1.4;
    private static final double ELONGATION_COST = 0.6;
    private static final double HINT_DIRECT_BONUS = 1.2;
    private static final double HINT_INFLECT_BONUS = 0.5;

    static final Set<String> STOP = new HashSet<String>(Arrays.asList(
            "は", "が", "を", "に", "で", "と", "も", "の", "へ", "や", "か", "ね", "よ",
            "わ", "お", "ご", "この", "その", "あの", "これ", "それ", "あれ", "ここ",
            "そこ", "どこ", "だれ", "なん", "なに", "です", "ます", "ました", "でした",
            "する", "した", "して", "ある", "いる", "なる", "なった", "いう", "ない",
            "そして", "しかし", "また", "それで", "だから", "ので", "から", "まで",
            "より", "など", "という", "そう", "こう", "どう", "どんな", "まず", "もし",
            "ほか", "場合", "私", "彼女", "彼", "たち", "もの", "こと", "とき",
            "って", "んだ", "てる", "てた", "じゃ", "では", "には", "とは", "にも",
            "だけ", "ばかり", "ほど", "くらい", "ぐらい", "のに", "けど", "けれど",
            "けれども", "だが", "でも", "ため", "よう", "はず", "わけ", "一"));

    // Longest suffixes first; expansion is fed back through the deinflector.
    private static final String[] CONT_SUFFIX = {
            "じまった", "じゃった", "ちまった", "ちゃった", "なきゃあ", "なくちゃ", "なくては", "じまう", "じゃう", "ちまう", "ちゃう",
            "っとく", "てった", "でった", "とった", "どいた", "なきゃ", "すか", "っす", "てぇ", "てく", "てた", "てっ", "てる",
            "でぇ", "でく", "でた", "でっ", "でる", "とく", "とる", "どく", "どる", "ねぇ", "ねえ"
    };
    private static final String[] CONT_EXPAND = {
            "でしまった", "でしまった", "てしまった", "てしまった", "なければ", "なくては", "ない", "でしまう", "でしまう", "てしまう",
            "てしまう", "っておく", "ていった", "でいった", "ておいた", "でおいた", "なければ", "ですか", "です", "たい", "ていく",
            "ていた", "てい", "ている", "だい", "でいく", "でいた", "でい", "でいる", "ておく", "ておる", "でおく", "でおる", "ない",
            "ない"
    };

    // Kyūjitai -> shinjitai folding for dictionary lookup only. Stored as
    // consecutive old/new char pairs to keep the table compact and literal.
    private static final String KYUJI_PAIRS =
            "學学國国體体氣気醫医發発來来實実變変廣広會会萬万舊旧寫写澤沢邊辺齋斎櫻桜壓圧驛駅" +
            "黑黒龍竜應応區区覺覚樂楽觀観關関歸帰驅駆經経輕軽缺欠劍剣險険縣県嚴厳號号碎砕濟済" +
            "辭辞壽寿獸獣從従處処證証乘乗條条靜静戰戦禪禅雙双總総莊荘臺台擇択擔担單単遲遅晝昼" +
            "蟲虫廳庁鐵鉄轉転點点黨党燈灯盜盗獨独貳弐賣売髮髪拔抜佛仏拂払辯弁寶宝沒没飜翻默黙" +
            "與与豫予餘余搖揺覽覧亂乱禮礼靈霊戀恋勞労樓楼爐炉繪絵價価假仮畫画懷懐壞壊勸勧卷巻" +
            "戲戯據拠峽峡曉暁勵励藝芸擊撃顯顕檢検權権獻献釋釈滿満溫温濕湿濱浜瀧滝澁渋灣湾爲為" +
            "爭争亞亜惡悪圓円營営榮栄鹽塩歐欧奧奥鷗鴎橫横穩穏龜亀僞偽繩縄聲声裝装斷断團団傳伝" +
            "腦脳廢廃讀読麥麦燒焼絕絶殘残淺浅踐践錢銭潛潜纖繊增増藏蔵臟臓巢巣屬属續続滯滞齒歯" +
            "疊畳觸触譯訳譽誉數数隨随穗穂醉酔髓髄攝摂竊窃專専圖図粹粋樞枢肅粛遞逓鑄鋳鎭鎮壹壱" +
            "隱隠圍囲擴拡歡歓陷陥顏顔犧犠挾挟狹狭薰薫徑径惠恵攜携繼継螢蛍劑剤蠶蚕慘惨兒児絲糸" +
            "收収將将剩剰壤壌釀醸囑嘱寢寝愼慎眞真盡尽壯壮彈弾拜拝蠻蛮祕秘瓣弁籠篭脫脱虛虚齊斉" +
            "德徳";
    private static final char KYUJI_MIN;
    private static final char KYUJI_MAX;
    private static final char[] KYUJI_MAP;

    /**
     * Null-safe read-only view over the precompiled LOUDS trie in
     * {@code assets/dict.bin}. Traversal is rank/select over a bitvector, so
     * only the compact dictionary buffers are held in memory.
     */
    private static final class Trie {
        private final DictBin d;

        Trie(DictBin d) {
            this.d = d;
        }

        int root(char c) {
            return d == null ? -1 : d.rootNode(c);
        }

        int child(int node, char c) {
            return d == null ? -1 : d.child(node, c);
        }

        int lookup(String word) {
            return d == null ? -1 : d.lookup(word);
        }

        boolean isWord(int node) {
            return d != null && d.isWord(node);
        }

        byte flags(int node) {
            return d == null ? 0 : d.flags(node);
        }

        byte pos(int node) {
            return d == null ? 0 : d.pos(node);
        }

        int rank(int node) {
            return d == null ? 0 : d.rank(node);
        }
    }

    private static volatile Trie trie;
    private static final HashMap<String, JMDict.InflectHit> INFLECT_CACHE =
            new HashMap<String, JMDict.InflectHit>();
    private static final JMDict.InflectHit NO_HIT = new JMDict.InflectHit(null, 0, 0);

    private static final double[][] TRANS = new double[POS_CLASSES][POS_CLASSES];
    private static final HashMap<Character, int[]> CONT_RULES =
            new HashMap<Character, int[]>();

    static {
        char kMin = Character.MAX_VALUE;
        char kMax = 0;
        for (int i = 0; i + 1 < KYUJI_PAIRS.length(); i += 2) {
            char old = KYUJI_PAIRS.charAt(i);
            if (old < kMin) kMin = old;
            if (old > kMax) kMax = old;
        }
        KYUJI_MIN = kMin;
        KYUJI_MAX = kMax;
        KYUJI_MAP = new char[(int) kMax - (int) kMin + 1];
        for (int i = 0; i + 1 < KYUJI_PAIRS.length(); i += 2) {
            KYUJI_MAP[KYUJI_PAIRS.charAt(i) - kMin] = KYUJI_PAIRS.charAt(i + 1);
        }

        // Positive = discouraged transition, negative = preferred.
        t(POS_NOUN, POS_PARTICLE, -0.35);
        t(POS_VERB, POS_PARTICLE, -0.35);
        t(POS_ADJ, POS_PARTICLE, -0.35);
        t(POS_PRONOUN, POS_PARTICLE, -0.30);
        t(POS_NUM, POS_PARTICLE, -0.20);
        t(POS_PARTICLE, POS_PARTICLE, 0.25);

        t(POS_VERB, POS_AUX, -0.50);
        t(POS_ADJ, POS_AUX, -0.45);
        t(POS_NOUN, POS_AUX, 0.20);
        t(POS_AUX, POS_AUX, -0.10);

        t(POS_PARTICLE, POS_VERB, -0.20);
        t(POS_PARTICLE, POS_ADJ, -0.15);
        t(POS_PARTICLE, POS_NOUN, -0.10);

        t(POS_VERB, POS_NOUN, 0.15);
        t(POS_ADJ, POS_NOUN, -0.15);
        t(POS_ADVERB, POS_VERB, -0.30);
        t(POS_ADVERB, POS_ADJ, -0.30);
        t(POS_ADVERB, POS_NOUN, -0.10);

        t(POS_AFFIX, POS_NOUN, -0.25);
        t(POS_AFFIX, POS_VERB, -0.20);
        t(POS_NOUN, POS_AFFIX, -0.25);
        t(POS_VERB, POS_AFFIX, -0.20);

        t(POS_NUM, POS_NOUN, -0.20);
        t(POS_NUM, POS_NUM, -0.10);
        t(POS_PRONOUN, POS_NOUN, 0.10);

        t(POS_CONJ, POS_NOUN, -0.10);
        t(POS_CONJ, POS_VERB, -0.10);
        t(POS_INTERJ, POS_NOUN, 0.10);
        t(POS_INTERJ, POS_VERB, 0.10);

        HashMap<Character, ArrayList<Integer>> grouped =
                new HashMap<Character, ArrayList<Integer>>();
        for (int i = 0; i < CONT_SUFFIX.length; i++) {
            String s = CONT_SUFFIX[i];
            char tail = s.charAt(s.length() - 1);
            ArrayList<Integer> list = grouped.get(tail);
            if (list == null) {
                list = new ArrayList<Integer>();
                grouped.put(tail, list);
            }
            list.add(i);
        }
        for (Map.Entry<Character, ArrayList<Integer>> e : grouped.entrySet()) {
            ArrayList<Integer> list = e.getValue();
            int[] arr = new int[list.size()];
            for (int i = 0; i < arr.length; i++) arr[i] = list.get(i);
            CONT_RULES.put(e.getKey(), arr);
        }
    }

    private static void t(int prev, int cur, double cost) {
        TRANS[prev][cur] = cost;
    }

    private Tokenizer() { }

    static void ensureReady(Context c) {
        if (trie != null) return;
        synchronized (Tokenizer.class) {
            if (trie != null) return;
            JMDict.load(c);
            JMNedict.load(c);
            JitenRank.load(c);
            DictBin d = JMDict.dict();
            trie = new Trie(d);
        }
    }

    static boolean isKanjiStart(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF)
                || (c >= 0x3400 && c <= 0x4DBF)
                || (c >= 0xF900 && c <= 0xFAFF)
                || c == '\u3006' || c == '\u3007';
    }

    static boolean isKanji(char c) {
        return isKanjiStart(c) || c == '\u3005';
    }

    static boolean isHira(char c) {
        return c >= 0x3040 && c <= 0x309F;
    }

    static boolean isKata(char c) {
        return ((c >= 0x30A1 && c <= 0x30FF) && c != '\u30FB')
                || c == '\u30FC' || c == '\u309B' || c == '\u309C';
    }

    static boolean isJapanese(char c) {
        return isKanji(c) || isHira(c) || isKata(c);
    }

    static boolean isDigitChar(char c) {
        return (c >= '0' && c <= '9') || (c >= '\uFF10' && c <= '\uFF19');
    }

    private static char foldKyuji(char c) {
        if (c < KYUJI_MIN || c > KYUJI_MAX) return c;
        char folded = KYUJI_MAP[c - KYUJI_MIN];
        return folded != 0 ? folded : c;
    }

    private static String foldKyuji(String s) {
        if (s == null || s.isEmpty()) return s;
        char[] chars = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < KYUJI_MIN || c > KYUJI_MAX) continue;
            char folded = KYUJI_MAP[c - KYUJI_MIN];
            if (folded != 0) {
                if (chars == null) chars = s.toCharArray();
                chars[i] = folded;
            }
        }
        return chars == null ? s : new String(chars);
    }

    private static char toTrieChar(char c) {
        if (c >= '0' && c <= '9') c = (char) (c - '0' + '\uFF10');
        return foldKyuji(c);
    }

    private static String toTrieString(String s) {
        if (s == null || s.isEmpty()) return s;
        char[] chars = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            char folded = toTrieChar(c);
            if (folded != c) {
                if (chars == null) chars = s.toCharArray();
                chars[i] = folded;
            }
        }
        return chars == null ? s : new String(chars);
    }

    private static boolean isAllDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (!isDigitChar(s.charAt(i))) return false;
        }
        return true;
    }

    private static boolean isParticleChar(char c) {
        return c == 'は' || c == 'が' || c == 'を' || c == 'に' || c == 'で'
                || c == 'と' || c == 'も' || c == 'へ' || c == 'や' || c == 'か'
                || c == 'の';
    }

    private static boolean isParticlePrefixChar(char c) {
        return c == 'は' || c == 'が' || c == 'を' || c == 'に' || c == 'で'
                || c == 'と' || c == 'も' || c == 'へ' || c == 'の';
    }

    /**
     * Rare all-hiragana words starting with a particle where the remainder is
     * a common dictionary word (にわたし, のなか, もとき, ...). These are
     * almost always a particle plus a following word rather than a real
     * single token; avoid checking the trie unless the cheap tests pass.
     */
    private static boolean isRareParticlePrefixed(Trie t, String text, int start,
                                                   int i, int j, int rank, char first) {
        if (j - i < 3 || rank <= PARTICLE_PREFIX_RANK || !isParticlePrefixChar(first)) {
            return false;
        }
        for (int k = i + 1; k < j; k++) {
            if (!isHira(text.charAt(start + k))) return false;
        }
        String remainder = text.substring(start + i + 1, start + j);
        int remNode = t.lookup(remainder);
        if (remNode < 0 || !t.isWord(remNode)) return false;
        int remRank = t.rank(remNode);
        return remRank > 0 && remRank < PARTICLE_PREFIX_REMAINDER_RANK;
    }

    private static String normalizeDigits(String text, int from, int to) {
        StringBuilder sb = new StringBuilder(to - from);
        for (int k = from; k < to; k++) {
            char c = text.charAt(k);
            sb.append((c >= '0' && c <= '9') ? (char) (c - '0' + '\uFF10') : c);
        }
        return sb.toString();
    }

    static boolean isKeepableWord(String word) {
        if (word == null || word.isEmpty()) return false;
        if (isAllDigits(word) || STOP.contains(word) || JMNedict.isName(word)) return false;
        if (word.length() >= 2) return true;
        char c = word.charAt(0);
        return isKanjiStart(c) && JMDict.isContentWord(word);
    }

    /**
     * Furigana hints collected from EPUB ruby markup. The base string is the
     * surface text shown in the book; the reading helps choose between
     * homographs and keeps ruby bases from being split or glued.
     */
    static final class RubyHints {
        private final HashMap<Character, String[]> byFirst;
        private final HashMap<String, String> readings;

        private RubyHints(HashMap<Character, String[]> byFirst,
                          HashMap<String, String> readings) {
            this.byFirst = byFirst;
            this.readings = readings;
        }

        static RubyHints of(Map<String, String> map) {
            if (map == null || map.isEmpty()) return null;
            HashMap<Character, ArrayList<String>> grouped =
                    new HashMap<Character, ArrayList<String>>();
            HashMap<String, String> readings = new HashMap<String, String>();
            for (Map.Entry<String, String> e : map.entrySet()) {
                String base = e.getKey();
                if (base == null || base.isEmpty()) continue;
                char c = base.charAt(0);
                ArrayList<String> list = grouped.get(c);
                if (list == null) {
                    list = new ArrayList<String>();
                    grouped.put(c, list);
                }
                list.add(base);
                String reading = e.getValue();
                if (reading != null && !reading.isEmpty()) readings.put(base, reading);
            }
            if (grouped.isEmpty()) return null;
            HashMap<Character, String[]> byFirst = new HashMap<Character, String[]>();
            for (Map.Entry<Character, ArrayList<String>> e : grouped.entrySet()) {
                byFirst.put(e.getKey(), e.getValue().toArray(new String[0]));
            }
            return new RubyHints(byFirst, readings);
        }

        /** Fills per-position longest matching base length and its reading. */
        void fill(String text, int start, int end, int[] lens, String[] reads) {
            for (int i = start; i < end; i++) {
                String[] cands = byFirst.get(text.charAt(i));
                if (cands == null) continue;
                int best = 0;
                String bestReading = null;
                for (String base : cands) {
                    int len = base.length();
                    if (len <= best || i + len > end) continue;
                    if (!text.regionMatches(i, base, 0, len)) continue;
                    best = len;
                    bestReading = readings.get(base);
                }
                if (best > 0) {
                    lens[i - start] = best;
                    reads[i - start] = bestReading;
                }
            }
        }
    }

    static void tokenize(String text, TokenConsumer consumer) {
        tokenize(text, null, consumer);
    }

    static void tokenize(String text, RubyHints hints, TokenConsumer consumer) {
        if (text == null || text.isEmpty()) return;
        Trie t = trie;
        if (t == null) return;
        int len = text.length();
        int i = 0;
        while (i < len) {
            char c = text.charAt(i);
            if (!isJapanese(c) && !isDigitChar(c)) {
                i++;
                continue;
            }
            boolean hasJp = isJapanese(c);
            int j = i + 1;
            while (j < len) {
                char cj = text.charAt(j);
                if (isJapanese(cj)) {
                    hasJp = true;
                    j++;
                } else if (isDigitChar(cj)) {
                    j++;
                } else {
                    break;
                }
            }
            if (hasJp) segmentSpan(t, text, i, j, hints, consumer);
            i = j;
        }
    }

    private static void segmentSpan(Trie t, String text, int start, int end,
                                    RubyHints hints, TokenConsumer consumer) {
        int n = end - start;
        if (n <= 0) return;

        int[] hintLen = new int[n];
        String[] hintRead = new String[n];
        if (hints != null) hints.fill(text, start, end, hintLen, hintRead);

        // Prefix count of emphatic marks, so elongation spans are found in O(1).
        int[] elongPrefix = new int[n + 1];
        for (int k = 0; k < n; k++) {
            char c = text.charAt(start + k);
            boolean mark = c == '\u30FC'
                    || (c == '\u3063' && k + 1 < n && text.charAt(start + k + 1) == '\u3063');
            elongPrefix[k + 1] = elongPrefix[k] + (mark ? 1 : 0);
        }

        double[][] dp = new double[STATES][n + 1];
        int[][] prevPos = new int[STATES][n + 1];
        byte[][] prevSlot = new byte[STATES][n + 1];
        String[][] lemmaTok = new String[STATES][n + 1];
        for (int s = 0; s < STATES; s++) {
            Arrays.fill(dp[s], Double.MAX_VALUE);
            Arrays.fill(prevPos[s], -1);
            Arrays.fill(prevSlot[s], (byte) -1);
        }
        dp[BOS][0] = 0.0;

        int[] activeSlot = new int[STATES];
        double[] activeBase = new double[STATES];
        EdgeBuffer edges = new EdgeBuffer(Math.max(64, n + 16));

        for (int i = 0; i < n; i++) {
            int activeCount = 0;
            int slotStart = (i == 0) ? BOS : 0;
            int slotEnd = (i == 0) ? BOS + 1 : POS_CLASSES;
            for (int slot = slotStart; slot < slotEnd; slot++) {
                if (dp[slot][i] < Double.MAX_VALUE / 2) {
                    activeSlot[activeCount] = slot;
                    activeBase[activeCount] = dp[slot][i];
                    activeCount++;
                }
            }
            if (activeCount == 0) continue;

            edges.reset();
            int absI = start + i;
            char ch0 = text.charAt(absI);
            int maxEnd = Math.min(n, i + MAX_WORD_LEN);

            // 1. Direct dictionary edges via the LOUDS trie.
            int maxStemRel = -1;
            boolean phraseLike = false;
            boolean hasAsciiDigit = (ch0 >= '0' && ch0 <= '9');
            int node = t.root(toTrieChar(ch0));
            for (int j = i + 1; node >= 0; ) {
                byte f = t.flags(node);
                if ((f & FLAG_STEM) != 0) maxStemRel = j;
                if ((f & FLAG_WORD) != 0) {
                    byte edgeClass = t.pos(node);
                    int r = t.rank(node);
                    boolean unranked = r <= 0;
                    if (unranked) r = DEFAULT_RANK;
                    char lastChar = text.charAt(start + j - 1);
                    boolean badPhrase = phraseLike && (r > PHRASE_RANK
                            || edgeClass == POS_PARTICLE
                            || ((isKanjiStart(ch0) || edgeClass == POS_CONJ)
                                && isParticleChar(lastChar) && r > 5000));
                    double penalty = (edgeClass == POS_EXPR && r > PHRASE_RANK)
                            ? EXPR_PENALTY
                            : (badPhrase ? PHRASE_PENALTY : 0.0);
                    if (isRareParticlePrefixed(t, text, start, i, j, r, ch0)) {
                        penalty += PARTICLE_PREFIX_PENALTY;
                    }
                    double c = BASE_WORD_COST + Math.log(r + 2.0)
                            + (unranked ? UNRANKED_PENALTY : 0.0)
                            + penalty;
                    if (hintLen[i] == j - i) c -= HINT_DIRECT_BONUS;
                    String lemma = hasAsciiDigit
                            ? normalizeDigits(text, absI, start + j)
                            : null;
                    edges.add(j, edgeClass, c, lemma);
                }
                if (j >= maxEnd) break;
                char nextChar = text.charAt(start + j);
                if (nextChar >= '0' && nextChar <= '9') hasAsciiDigit = true;
                if (!phraseLike && isParticleChar(nextChar) && (f & FLAG_WORD) != 0
                        && (j - i >= 2 || isKanjiStart(ch0))) {
                    phraseLike = true;
                }
                node = t.child(node, toTrieChar(nextChar));
                j++;
            }

            // 2. Stem-gated inflected edges via cached Deinflector.
            if (maxStemRel >= 0) {
                int hiraLimit = Math.min(maxEnd, maxStemRel + 10);
                int hiraEnd = maxStemRel;
                while (hiraEnd < hiraLimit && isHira(text.charAt(start + hiraEnd))) {
                    hiraEnd++;
                }
                for (int j = hiraEnd; j >= i + 2; j--) {
                    if (!isHira(text.charAt(start + j - 1))) continue;
                    String surface = foldKyuji(text.substring(absI, start + j));
                    JMDict.InflectHit hit = cachedInflection(surface);
                    if (hit != null) {
                        byte edgeClass = JMDict.posClassOf(hit.lemma);
                        double c = BASE_WORD_COST + Math.log(hit.rank + 2.0)
                                + (hit.rank >= DEFAULT_RANK ? UNRANKED_PENALTY : 0.0)
                                + INFLECT_BASE_COST + INFLECT_STEP_COST * hit.steps;
                        if (hintLen[i] > 0 && hintRead[i] != null
                                && j - i >= hintLen[i]
                                && JMDict.readingMatches(hit.lemma, hintRead[i])) {
                            c -= HINT_INFLECT_BONUS;
                        }
                        edges.add(j, edgeClass, c, hit.lemma);
                    }
                }
            }

            // 3. Colloquial contraction edges (食べてる -> 食べる, 行かなきゃ -> 行く).
            // Only after a real dictionary stem: contractions follow verbs.
            if (maxStemRel >= 0) {
                int contEnd = Math.min(n, i + MAX_WORD_LEN + 4);
                for (int j = i + 2; j <= contEnd; j++) {
                    int[] rules = CONT_RULES.get(text.charAt(start + j - 1));
                    if (rules == null) continue;
                    for (int ri = 0; ri < rules.length; ri++) {
                        int r = rules[ri];
                        String suffix = CONT_SUFFIX[r];
                        int sl = suffix.length();
                        int prefixEnd = start + j - sl;
                        if (prefixEnd - start < Math.max(1, maxStemRel)) continue;
                        if (!text.regionMatches(prefixEnd, suffix, 0, sl)) continue;
                        String expanded = foldKyuji(
                                text.substring(absI, prefixEnd) + CONT_EXPAND[r]);
                        JMDict.InflectHit hit = cachedContraction(expanded);
                        if (hit == null) continue;
                        byte edgeClass = JMDict.posClassOf(hit.lemma);
                        double c = BASE_WORD_COST + Math.log(hit.rank + 2.0)
                                + (hit.rank >= DEFAULT_RANK ? UNRANKED_PENALTY : 0.0)
                                + CONTRACTION_COST + INFLECT_STEP_COST * hit.steps;
                        if (hintLen[i] > 0 && hintRead[i] != null
                                && j - i >= hintLen[i]
                                && JMDict.readingMatches(hit.lemma, hintRead[i])) {
                            c -= HINT_INFLECT_BONUS;
                        }
                        edges.add(j, edgeClass, c, hit.lemma);
                    }
                }
            }

            // 4. Emphatic elongation fallback (すごーい -> すごい, やっばっっ -> やばい).
            for (int j = i + 2; j <= maxEnd; j++) {
                if (elongPrefix[j] - elongPrefix[i] == 0) continue;
                String surface = text.substring(absI, start + j);
                String[] candidates = elongationCandidates(surface);
                if (candidates == null) continue;
                boolean found = false;
                double bestCost = Double.MAX_VALUE;
                byte bestClass = POS_UNKNOWN;
                String bestLemma = null;
                for (int ci = 0; ci < candidates.length; ci++) {
                    String lookupForm = toTrieString(candidates[ci]);
                    String lemma;
                    byte edgeClass;
                    int r;
                    int node2 = t.lookup(lookupForm);
                    if (node2 >= 0 && t.isWord(node2)) {
                        lemma = lookupForm;
                        edgeClass = t.pos(node2);
                        r = t.rank(node2) > 0 ? t.rank(node2) : DEFAULT_RANK;
                    } else {
                        JMDict.InflectHit hit = cachedInflection(lookupForm);
                        if (hit == null) continue;
                        lemma = hit.lemma;
                        edgeClass = JMDict.posClassOf(hit.lemma);
                        r = hit.rank;
                    }
                    double c = BASE_WORD_COST + Math.log(r + 2.0)
                            + (r >= DEFAULT_RANK ? UNRANKED_PENALTY : 0.0)
                            + ELONGATION_COST;
                    if (hintLen[i] == j - i) c -= HINT_DIRECT_BONUS;
                    // Candidates are ordered base-before-+い, so strict <
                    // keeps the base form on equal cost.
                    if (!found || c < bestCost) {
                        found = true;
                        bestCost = c;
                        bestClass = edgeClass;
                        bestLemma = lemma;
                    }
                }
                if (found) edges.add(j, bestClass, bestCost, bestLemma);
            }

            // 5. Unknown / OOV fallback edges.
            if (isDigitChar(ch0)) {
                int dEnd = i + 1;
                while (dEnd < maxEnd && isDigitChar(text.charAt(start + dEnd))) dEnd++;
                double cd = BASE_WORD_COST + Math.log(100.0);
                edges.add(dEnd, POS_NUM, cd, null);
            } else if (isKanjiStart(ch0)) {
                double c1 = UNK_KANJI_BASE;
                edges.add(i + 1, POS_NOUN, c1, null);
                int kMax = Math.min(n, i + MAX_KANJI_FALLBACK);
                for (int j = i + 2; j <= kMax; j++) {
                    if (!isKanji(text.charAt(start + j - 1))) break;
                    double ck = UNK_KANJI_BASE + UNK_KANJI_STEP * (j - i - 1);
                    edges.add(j, POS_NOUN, ck, null);
                }
            } else if (isKata(ch0)) {
                double c1 = UNK_CHAR_COST;
                edges.add(i + 1, POS_NOUN, c1, null);
                for (int j = i + 2; j <= maxEnd; j++) {
                    if (!isKata(text.charAt(start + j - 1))) break;
                    double ck = UNK_KATA_BASE + UNK_KATA_STEP * (j - i - 1);
                    edges.add(j, POS_NOUN, ck, null);
                }
            } else {
                double c1 = UNK_CHAR_COST;
                edges.add(i + 1, POS_UNKNOWN, c1, null);
            }

            // Relax every generated edge once over all active predecessor
            // states. Edges and unary costs are independent of the slot, so
            // only the cheapest transition per edge needs to be considered.
            for (int e = 0; e < edges.count; e++) {
                int edgeEnd = edges.end[e];
                byte edgeClass = edges.cls[e];
                double unary = edges.cost[e];
                String lemma = edges.lemma[e];
                double best = Double.MAX_VALUE;
                int bestPrevSlot = -1;
                for (int a = 0; a < activeCount; a++) {
                    int prevSlotIdx = activeSlot[a];
                    byte prevClass = prevSlotIdx == BOS ? (byte) -1 : (byte) prevSlotIdx;
                    double candidate = activeBase[a] + transition(prevClass, edgeClass);
                    if (candidate < best) {
                        best = candidate;
                        bestPrevSlot = prevSlotIdx;
                    }
                }
                if (bestPrevSlot < 0) continue;
                relax(dp, prevPos, prevSlot, lemmaTok, edgeEnd, best + unary, i,
                        bestPrevSlot, edgeClass, lemma);
            }
        }

        int bestSlot = POS_UNKNOWN;
        double bestCost = Double.MAX_VALUE;
        for (int s = 0; s < POS_CLASSES; s++) {
            if (dp[s][n] < bestCost) {
                bestCost = dp[s][n];
                bestSlot = s;
            }
        }
        if (bestCost >= Double.MAX_VALUE / 2) bestSlot = POS_UNKNOWN;

        // Reconstruct the winning path in reverse, then emit in forward order.
        int count = 0;
        int[] edgeStarts = new int[n];
        int[] edgeEnds = new int[n];
        String[] edgeLemmas = new String[n];
        int cur = n;
        int slot = bestSlot;
        while (cur > 0) {
            int p = prevPos[slot][cur];
            if (p < 0) break;
            edgeStarts[count] = p;
            edgeEnds[count] = cur;
            edgeLemmas[count] = lemmaTok[slot][cur];
            int ps = prevSlot[slot][cur];
            cur = p;
            slot = ps;
            count++;
        }
        for (int idx = count - 1; idx >= 0; idx--) {
            int s = edgeStarts[idx];
            int e = edgeEnds[idx];
            String word = edgeLemmas[idx] != null
                    ? edgeLemmas[idx]
                    : text.substring(start + s, start + e);
            if (!isKeepableWord(word)) continue;
            consumer.onToken(word, start + s);
        }
    }

    private static void relax(double[][] dp, int[][] prevPos,
                              byte[][] prevSlot, String[][] lemmaTok,
                              int j, double cost, int i, int slot,
                              byte edgeClass, String lemma) {
        int nextSlot = (edgeClass >= 0 && edgeClass < POS_CLASSES)
                ? edgeClass : POS_UNKNOWN;
        // Keep the old slot-major tie-breaking: on equal cost, the lower
        // predecessor slot wins, and among edges from the same slot the first
        // edge generated wins.
        if (cost < dp[nextSlot][j]
                || (cost == dp[nextSlot][j] && slot < prevSlot[nextSlot][j])) {
            dp[nextSlot][j] = cost;
            prevPos[nextSlot][j] = i;
            prevSlot[nextSlot][j] = (byte) slot;
            lemmaTok[nextSlot][j] = lemma;
        }
    }

    /** Growable per-position edge scratch space, reused for a whole span. */
    private static final class EdgeBuffer {
        int[] end;
        byte[] cls;
        double[] cost;
        String[] lemma;
        int count;

        EdgeBuffer(int capacity) {
            end = new int[capacity];
            cls = new byte[capacity];
            cost = new double[capacity];
            lemma = new String[capacity];
        }

        void reset() {
            count = 0;
        }

        void add(int edgeEnd, byte edgeClass, double unaryCost, String edgeLemma) {
            if (count == end.length) grow();
            end[count] = edgeEnd;
            cls[count] = edgeClass;
            cost[count] = unaryCost;
            lemma[count] = edgeLemma;
            count++;
        }

        private void grow() {
            int capacity = Math.max(16, end.length * 2);
            end = Arrays.copyOf(end, capacity);
            cls = Arrays.copyOf(cls, capacity);
            cost = Arrays.copyOf(cost, capacity);
            lemma = Arrays.copyOf(lemma, capacity);
        }
    }

    private static double transition(byte prev, byte cur) {
        if (prev < 0) return startCost(cur);
        return TRANS[prev][cur];
    }

    private static double startCost(byte cur) {
        if (cur == POS_PARTICLE) return 1.5;
        if (cur == POS_AUX) return 0.3;
        if (cur == POS_CONJ || cur == POS_INTERJ) return -0.1;
        return 0.0;
    }

    private static String normalizeElongation(String s) {
        StringBuilder out = new StringBuilder(s.length());
        char prev = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\u30FC') continue;              // drop ー
            if (c == '\u3063' && prev == '\u3063') continue; // collapse っっ
            out.append(c);
            prev = c;
        }
        return out.toString();
    }

    /**
     * Builds normalized forms for emphatic spellings. In addition to the
     * standard ー removal / っっ collapse it strips inserted small っ and
     * retries i-adjective stems (やっばっっ -> やば -> やばい, かわいー ->
     * かわいい).
     */
    private static String[] elongationCandidates(String surface) {
        String norm = normalizeElongation(surface);
        if (norm.equals(surface)) return null;
        ArrayList<String> list = new ArrayList<String>(4);
        // Base forms first so ties prefer norm over norm + い (and the
        // stripped stem over stripped + い).
        addElongCandidate(list, norm);
        addElongCandidate(list, norm + "\u3044");
        String stripped = stripSmallTsu(norm);
        addElongCandidate(list, stripped);
        addElongCandidate(list, stripped + "\u3044");
        if (list.isEmpty()) return null;
        return list.toArray(new String[list.size()]);
    }

    private static void addElongCandidate(ArrayList<String> list, String s) {
        if (s == null || s.length() < 2) return;
        if (!list.contains(s)) list.add(s);
    }

    private static String stripSmallTsu(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\u3063') out.append(c);
        }
        return out.toString();
    }

    /**
     * Resolves a contraction expansion, following chained table expansions
     * such as なくちゃ -> なくては -> ない before deinflecting.
     */
    private static JMDict.InflectHit cachedContraction(String surface) {
        String expanded = surface;
        JMDict.InflectHit hit = cachedInflection(expanded);
        for (int pass = 0; hit == null && pass < 3; pass++) {
            String next = expandContractionOnce(expanded);
            if (next == null || next.equals(expanded)) break;
            expanded = next;
            hit = cachedInflection(expanded);
        }
        return hit;
    }

    /** Applies the longest trailing colloquial contraction table entry once. */
    private static String expandContractionOnce(String s) {
        if (s == null || s.length() < 2) return null;
        int[] rules = CONT_RULES.get(s.charAt(s.length() - 1));
        if (rules == null) return null;
        for (int ri = 0; ri < rules.length; ri++) {
            int r = rules[ri];
            String suffix = CONT_SUFFIX[r];
            int sl = suffix.length();
            if (s.length() <= sl) continue;
            if (s.regionMatches(s.length() - sl, suffix, 0, sl)) {
                return s.substring(0, s.length() - sl) + CONT_EXPAND[r];
            }
        }
        return null;
    }

    private static JMDict.InflectHit cachedInflection(String surface) {
        synchronized (INFLECT_CACHE) {
            JMDict.InflectHit hit = INFLECT_CACHE.get(surface);
            if (hit != null) return hit == NO_HIT ? null : hit;
        }
        JMDict.InflectHit computed = JMDict.bestInflection(surface);
        synchronized (INFLECT_CACHE) {
            if (INFLECT_CACHE.size() >= MAX_INFLECT_CACHE) INFLECT_CACHE.clear();
            INFLECT_CACHE.put(surface, computed != null ? computed : NO_HIT);
        }
        return computed;
    }
}
