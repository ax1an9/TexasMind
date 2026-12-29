package com.texasholdem.common.protocol;

public class SessionReplacedMessage extends ServerMessage {
    private String reason;

    public SessionReplacedMessage() {
        super("SESSION_REPLACED");
    }

    public SessionReplacedMessage(String reason) {
        super("SESSION_REPLACED");
        this.reason = reason;
    }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
}
