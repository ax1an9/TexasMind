package com.texasholdem.ai.algo;

import com.texasholdem.core.model.Card;
import com.texasholdem.core.model.GamePhase;
import com.texasholdem.core.model.Suit;

import java.util.Arrays;
import java.util.List;

/**
 * Pure-domain board texture, draw potential, and river blocker analyzer.
 * Derives strategic features strictly from visible board cards and hero hole cards
 * (zero coupling to opponent HUD statistics or persistence).
 */
public final class BoardTextureAnalyzer {

    public enum BoardTexture {
        PREFLOP, DRY, WET, PAIRED
    }

    public enum DrawType {
        NONE, GUTSHOT, OESD, FLUSH_DRAW, COMBO_DRAW
    }

    private BoardTextureAnalyzer() {
    }

    public static Analysis analyze(List<Card> holeCards, List<Card> board, GamePhase phase) {
        if (board == null || board.size() < 3 || phase == GamePhase.PRE_FLOP) {
            return new Analysis(BoardTexture.PREFLOP, DrawType.NONE, false, 0.0d);
        }

        BoardTexture texture = classifyBoard(board);
        boolean isRiver = (phase == GamePhase.RIVER || board.size() >= 5);
        DrawType draw = isRiver ? DrawType.NONE : detectDraw(holeCards, board);
        boolean blocker = detectBlocker(holeCards, board);
        double bonus = computeDrawBonus(draw, board.size(), texture);

        return new Analysis(texture, draw, blocker, bonus);
    }

    /**
     * Delegates to {@link BetSizingPolicy#potFractionsFor(GamePhase, BoardTexture)}.
     */
    public static double[] recommendedPotFractions(GamePhase phase, BoardTexture texture) {
        return BetSizingPolicy.potFractionsFor(phase, texture);
    }

    private static BoardTexture classifyBoard(List<Card> board) {
        int[] rankCounts = new int[15];
        int[] suitCounts = new int[Suit.values().length];
        int[] ranks = new int[board.size()];

        for (int i = 0; i < board.size(); i++) {
            Card c = board.get(i);
            int rv = c.getRank().getValue();
            rankCounts[rv]++;
            suitCounts[c.getSuit().ordinal()]++;
            ranks[i] = rv;
        }

        boolean paired = false;
        for (int r = 2; r <= 14; r++) {
            if (rankCounts[r] >= 2) {
                paired = true;
                break;
            }
        }
        if (paired) {
            return BoardTexture.PAIRED;
        }

        int maxSuit = 0;
        for (int sc : suitCounts) {
            if (sc > maxSuit) maxSuit = sc;
        }
        if (maxSuit >= 3) {
            return BoardTexture.WET;
        }

        // Check connectedness (3 cards within a 4-rank span or 2+ adjacent gaps)
        Arrays.sort(ranks);
        int closePairs = 0;
        for (int i = 1; i < ranks.length; i++) {
            int diff = ranks[i] - ranks[i - 1];
            if (diff == 1 || diff == 2) {
                closePairs++;
            }
        }
        if (closePairs >= 2 || (maxSuit >= 2 && closePairs >= 1)) {
            return BoardTexture.WET;
        }
        return BoardTexture.DRY;
    }

    private static DrawType detectDraw(List<Card> holeCards, List<Card> board) {
        if (holeCards == null || holeCards.size() < 2) {
            return DrawType.NONE;
        }

        // 1. Flush draw: 4 cards of the same suit with at least 1 in hero's hole cards
        int[] totalSuits = new int[Suit.values().length];
        int[] heroSuits = new int[Suit.values().length];
        for (Card c : board) {
            totalSuits[c.getSuit().ordinal()]++;
        }
        for (Card c : holeCards) {
            totalSuits[c.getSuit().ordinal()]++;
            heroSuits[c.getSuit().ordinal()]++;
        }
        boolean flushDraw = false;
        for (int s = 0; s < totalSuits.length; s++) {
            if (totalSuits[s] == 4 && heroSuits[s] >= 1) {
                flushDraw = true;
                break;
            }
        }

        // 2. Straight draw: check 5-card windows on rank bitmask (Ace counts as 14 and 1)
        boolean[] present = new boolean[15];
        boolean[] heroRank = new boolean[15];
        for (Card c : board) {
            int r = c.getRank().getValue();
            present[r] = true;
            if (r == 14) present[1] = true;
        }
        for (Card c : holeCards) {
            int r = c.getRank().getValue();
            present[r] = true;
            heroRank[r] = true;
            if (r == 14) {
                present[1] = true;
                heroRank[1] = true;
            }
        }

        // Already made a straight?
        for (int low = 1; low <= 10; low++) {
            int count = 0;
            for (int r = low; r < low + 5; r++) {
                if (present[r]) count++;
            }
            if (count == 5) {
                return flushDraw ? DrawType.FLUSH_DRAW : DrawType.NONE;
            }
        }

        int missingOuts = 0;
        boolean[] countedOut = new boolean[15];
        for (int low = 1; low <= 10; low++) {
            int count = 0;
            int heroContrib = 0;
            int missingRank = -1;
            for (int r = low; r < low + 5; r++) {
                if (present[r]) {
                    count++;
                    if (heroRank[r]) heroContrib++;
                } else {
                    missingRank = r;
                }
            }
            if (count == 4 && heroContrib >= 1 && missingRank >= 1) {
                int normOut = missingRank == 1 ? 14 : missingRank;
                if (!countedOut[normOut]) {
                    countedOut[normOut] = true;
                    missingOuts++;
                }
            }
        }

        boolean oesd = missingOuts >= 2;
        boolean gutshot = missingOuts == 1;

        if (flushDraw && (oesd || gutshot)) return DrawType.COMBO_DRAW;
        if (flushDraw) return DrawType.FLUSH_DRAW;
        if (oesd) return DrawType.OESD;
        if (gutshot) return DrawType.GUTSHOT;
        return DrawType.NONE;
    }

    /**
     * Detects high-value bluff blockers (e.g., holding Ace/King of a 3+ flush board suit,
     * or holding an Ace/King overcard on a coordinated board).
     */
    private static boolean detectBlocker(List<Card> holeCards, List<Card> board) {
        if (holeCards == null || holeCards.size() < 2 || board == null || board.size() < 3) {
            return false;
        }
        int[] boardSuits = new int[Suit.values().length];
        int maxBoardRank = 0;
        for (Card c : board) {
            boardSuits[c.getSuit().ordinal()]++;
            if (c.getRank().getValue() > maxBoardRank) {
                maxBoardRank = c.getRank().getValue();
            }
        }

        for (Card h : holeCards) {
            int rv = h.getRank().getValue();
            // Nut/second-nut flush blocker on 3+ suited board
            if (boardSuits[h.getSuit().ordinal()] >= 3 && rv >= 13) {
                return true;
            }
            // Ace blocker on high board
            if (rv == 14 && maxBoardRank >= 11) {
                return true;
            }
        }
        return false;
    }

    private static double computeDrawBonus(DrawType draw, int boardSize, BoardTexture texture) {
        if (draw == DrawType.NONE || boardSize >= 5) {
            return 0.0d;
        }
        boolean flop = (boardSize == 3);
        double raw;
        switch (draw) {
            case COMBO_DRAW: raw = flop ? 0.24d : 0.14d; break;
            case FLUSH_DRAW: raw = flop ? 0.16d : 0.09d; break;
            case OESD:       raw = flop ? 0.14d : 0.08d; break;
            case GUTSHOT:    raw = flop ? 0.06d : 0.03d; break;
            default:         return 0.0d;
        }
        // Discount draw equity on paired boards due to full-house / redraw risk
        return texture == BoardTexture.PAIRED ? (raw * 0.5d) : raw;
    }

    public static final class Analysis {
        private final BoardTexture texture;
        private final DrawType drawType;
        private final boolean hasBlocker;
        private final double drawEquityBonus;

        public Analysis(BoardTexture texture, DrawType drawType, boolean hasBlocker, double drawEquityBonus) {
            this.texture = texture;
            this.drawType = drawType;
            this.hasBlocker = hasBlocker;
            this.drawEquityBonus = drawEquityBonus;
        }

        public BoardTexture getTexture() { return texture; }
        public DrawType getDrawType() { return drawType; }
        public boolean hasBlocker() { return hasBlocker; }
        public double getDrawEquityBonus() { return drawEquityBonus; }
        public boolean hasDraw() { return drawType != DrawType.NONE; }
    }
}
