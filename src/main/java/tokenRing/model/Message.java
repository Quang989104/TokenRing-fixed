package tokenRing.model;

import java.util.List;
import com.google.gson.Gson;

public class Message {
    public String type; // TOKEN, DATA, TOKEN_ACK, HEARTBEAT, ELECTION, JOIN, LEAVE, UPDATE_RING
    public String from;
    public String to;
    public String payload;
    public String initiator;
    public int electionId;
    public long timestamp;

    // Ai đang cầm token (dùng trong HEARTBEAT)
    public String tokenHolder;

    private static final Gson gson = new Gson();

    public String toJson() {
        return gson.toJson(this);
    }

    public static Message fromJson(String json) {
        return gson.fromJson(json, Message.class);
    }

    public NodeInfo node;
    public List<NodeInfo> ring;
}
