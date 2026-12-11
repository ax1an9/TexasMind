package com.texasholdem.server.stats;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.List;

@Document(collection = "player_profiles")
@Data
public class PlayerProfile {
    @Id
    private String id;
    private String displayName;
    private String createdAt;
    private String updatedAt;
    private StatsWindow allTime = new StatsWindow();
    private StatsWindow recent = new StatsWindow();
    private StatsWindow currentSession = new StatsWindow();

    {
        recent.setWindowSize(500);
    }

    @Data
    public static class StatsWindow {
        private int windowSize = 0;
        private int handsPlayed = 0;
        private String lastSessionId;
        private List<String> handIds = new ArrayList<>();
        private List<HandStatRecord> records = new ArrayList<>();
        private StatEntry vpip = new StatEntry();
        private StatEntry pfr = new StatEntry();
        private StatEntry threeBet = new StatEntry();
        private StatEntry af = new StatEntry();
        private StatEntry wtsd = new StatEntry();
        private StatEntry wsd = new StatEntry();
        private StatEntry foldToCbet = new StatEntry();
        private int aggressiveActions = 0;

        public void resetAll() {
            this.handsPlayed = 0;
            this.handIds.clear();
            this.records.clear();
            this.vpip.reset();
            this.pfr.reset();
            this.threeBet.reset();
            this.af.reset();
            this.wtsd.reset();
            this.wsd.reset();
            this.foldToCbet.reset();
            this.aggressiveActions = 0;
        }
    }

    @Data
    public static class HandStatRecord {
        private String handId;
        private boolean vpip;
        private boolean pfr;
        private boolean threeBetOpportunity;
        private boolean threeBet;
        private int aggressiveActions;
        private int postFlopActions;
        private boolean reachedShowdown;
        private boolean wonAtShowdown;
        private boolean facesCbet;
        private boolean foldedToCbet;

        public static HandStatRecord from(String handId, StatsCalculator.HandStatsUpdate update) {
            HandStatRecord r = new HandStatRecord();
            r.setHandId(handId);
            r.setVpip(update.isVpip());
            r.setPfr(update.isPfr());
            r.setThreeBetOpportunity(update.isThreeBetOpportunity());
            r.setThreeBet(update.isThreeBet());
            r.setAggressiveActions(update.getAggressiveActions());
            r.setPostFlopActions(update.getPostFlopActions());
            r.setReachedShowdown(update.isReachedShowdown());
            r.setWonAtShowdown(update.isWonAtShowdown());
            r.setFacesCbet(update.isFacesCbet());
            r.setFoldedToCbet(update.isFoldedToCbet());
            return r;
        }
    }
}
