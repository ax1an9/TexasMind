package com.texasholdem.common.protocol;

public class RoomResumeMessage extends ServerMessage {
    private boolean resumed;
    private String roomId;
    private String roomName;
    private String reason;

    public RoomResumeMessage() {
        super("ROOM_RESUME");
    }

    public RoomResumeMessage(boolean resumed, String roomId, String roomName, String reason) {
        super("ROOM_RESUME");
        this.resumed = resumed;
        this.roomId = roomId;
        this.roomName = roomName;
        this.reason = reason;
    }

    public boolean isResumed() { return resumed; }
    public void setResumed(boolean resumed) { this.resumed = resumed; }
    public String getRoomId() { return roomId; }
    public void setRoomId(String roomId) { this.roomId = roomId; }
    public String getRoomName() { return roomName; }
    public void setRoomName(String roomName) { this.roomName = roomName; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
}
