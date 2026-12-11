package com.texasholdem.server.stats;

import lombok.Data;

@Data
public class StatEntry {
    private double value = 0.0;
    private int opportunities = 0;
    private int count = 0;

    public void increment() {
        this.count++;
        this.opportunities++;
        recalculate();
    }

    public void addOpportunity() {
        this.opportunities++;
        recalculate();
    }

    public void decrement() {
        this.count = Math.max(0, this.count - 1);
        this.opportunities = Math.max(0, this.opportunities - 1);
        recalculate();
    }

    public void removeOpportunity() {
        this.opportunities = Math.max(0, this.opportunities - 1);
        if (this.count > this.opportunities) {
            this.count = this.opportunities;
        }
        recalculate();
    }

    public void reset() {
        this.count = 0;
        this.opportunities = 0;
        this.value = 0.0;
    }

    public void recalculate() {
        this.value = opportunities > 0 ? (double) count / opportunities : 0.0;
    }
}
