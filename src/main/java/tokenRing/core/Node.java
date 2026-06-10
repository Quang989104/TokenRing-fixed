package tokenRing.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import tokenRing.model.Message;
import tokenRing.model.NodeInfo;
import tokenRing.network.Client;
import tokenRing.network.Server;
import tokenRing.network.UdpHeartbeat;
import tokenRing.network.UdpServer;

public class Node {
    public String id;
    public int myId;

    public NodeInfo self;
    public List<NodeInfo> ring = new CopyOnWriteArrayList<>();

    public volatile boolean hasToken = false;
    public volatile long lastTokenTime = 0;
    public volatile boolean electionInProgress = false;
    public volatile long tokenSentTime = 0;
    public volatile String tokenSentTo = null;
    public volatile boolean tokenAckReceived = false;
    public AtomicBoolean isSendingToken = new AtomicBoolean(false);

    // Ai đang cầm token (cập nhật qua heartbeat)
    public volatile String currentTokenHolder = null;

    public Map<String, Long> lastSeen = new ConcurrentHashMap<>();
    public long holdDelay = 500;

    // ================= CHAT =================
    public final LinkedBlockingQueue<String> tokenInput = new LinkedBlockingQueue<>(1);

    // Log các tin nhắn bị pending khi chưa có token
    public final List<String> pendingChatLog = new CopyOnWriteArrayList<>();

    public Node(String id, int myId, NodeInfo self, List<NodeInfo> ring) {
        this.id = id;
        this.myId = myId;
        this.self = self;
        this.ring.addAll(ring);
        this.lastSeen.put(id, System.currentTimeMillis());
    }

    public void start() {
        new Server(this).start();
        new UdpHeartbeat(this).start();
        new UdpServer(this).start();
        new FailureDetector(this).start();
    }

    // ================= TOKEN =================
    public void onReceiveToken() {
        if (isSendingToken.get()) {
            System.out.println(id + " ⚠️  duplicate TOKEN received while sending - dropping");
            return;
        }

        hasToken = true;
        currentTokenHolder = id;
        lastTokenTime = System.currentTimeMillis();
        System.out.println("\u001B[32m" + id + " got TOKEN\u001B[0m");

        if (!hasQuorum()) {
            System.out.println("\u001B[31m" + id + " ⚠️  NO QUORUM while holding token - dropping token to prevent duplicate/split-brain\u001B[0m");
            printCapWarning();
            hasToken = false;
            currentTokenHolder = null;
            return;
        }

        tokenInput.clear();

        System.out.println("\n\u001B[32m┌────────────────────────────────────────────────────────┐");
        System.out.println("│ [" + id + "] 🎫 BẠN ĐANG GIỮ TOKEN!                               │");
        System.out.println("│ Thời gian chờ: " + holdDelay + "ms                                    │");
        System.out.println("│ Lệnh:                                                  │");
        System.out.println("│   chat <nội dung>  → Gửi cho cả nhóm rồi chuyển token │");
        System.out.println("│   next             → Bỏ qua, chuyển token ngay         │");
        System.out.println("└────────────────────────────────────────────────────────┘\u001B[0m");

        try {
            String input = tokenInput.poll(holdDelay, TimeUnit.MILLISECONDS);

            if (input == null) {
                System.out.println("\u001B[33m[" + id + "] ⏰ Hết thời gian (" + holdDelay + "ms). Tự động chuyển token.\u001B[0m");

            } else if (input.toLowerCase().startsWith("chat ")) {
                String payload = input.substring(5).trim();
                System.out.println("\u001B[32m[" + id + "] 💬 Gửi cho cả nhóm: " + payload + "\u001B[0m");
                Message m = new Message();
                m.type = "DATA";
                m.from = id;
                m.to = "ALL";
                m.payload = payload;
                m.timestamp = System.currentTimeMillis();
                broadcast(m);

            } else if (input.equalsIgnoreCase("next")) {
                System.out.println("\u001B[32m[" + id + "] ⏩ Chuyển token ngay theo yêu cầu.\u001B[0m");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        hasToken = false;
        currentTokenHolder = null;
        forwardToken();
    }

    // ================= CHAT: nhận lệnh từ stdin =================
    public void submitInput(String input) {
        if (!hasToken) {
            // Lưu log pending, KHÔNG gửi
            String logEntry = "[PENDING LOG] [" + id + "] Gõ lúc token đang ở "
                    + (currentTokenHolder != null ? currentTokenHolder : "?")
                    + " → \"" + input + "\" (chưa gửi, chờ đến lượt)";
            pendingChatLog.add(logEntry);
            System.out.println("\u001B[33m" + logEntry + "\u001B[0m");
            System.out.println("\u001B[33m[" + id + "] ℹ️  Token đang ở node "
                    + (currentTokenHolder != null ? currentTokenHolder : "?")
                    + ". Tin nhắn đã được log lại, sẽ không gửi đi.\u001B[0m");
            return;
        }
        boolean accepted = tokenInput.offer(input);
        if (!accepted) {
            System.out.println("\u001B[33m[" + id + "] ⚠️  Đang xử lý lệnh trước, vui lòng thử lại.\u001B[0m");
        }
    }

    public void forwardToken() {
        NodeInfo next = findNextAlive();

        if (next == null || next.id.equals(id)) {
            if (!hasQuorum()) {
                System.out.println("\u001B[31m" + id + " ⚠️  No next node and NO QUORUM - dropping token to prevent split-brain\u001B[0m");
                printCapWarning();
                hasToken = false;
                currentTokenHolder = null;
            } else {
                System.out.println(id + " only node in ring - keeping token");
                hasToken = true;
                currentTokenHolder = id;
            }
            return;
        }

        Message token = new Message();
        token.type = "TOKEN";
        token.from = id;
        token.timestamp = System.currentTimeMillis();

        isSendingToken.set(true);
        hasToken = false;
        currentTokenHolder = next.id; // dự kiến next sẽ cầm
        lastTokenTime = System.currentTimeMillis();
        sendWithAckTimeout(next, token, 3000);
    }

    // ================= DATA (nhận) =================
    public void handleData(Message m) {
        if ("ALL".equals(m.to)) {
            System.out.println("\n\u001B[34m[GROUP CHAT - NODE " + m.from + "] >> " + m.payload + "\u001B[0m\n");
        } else if (m.to.equals(id)) {
            System.out.println("\u001B[34m[PRIVATE MSG TỪ " + m.from + "]: " + m.payload + "\u001B[0m");
        }
    }

    // ================= HEARTBEAT =================
    public boolean isAlive(NodeInfo n) {
        if (n == null) return false;
        if (n.id.equals(id)) return true;
        return System.currentTimeMillis() - lastSeen.getOrDefault(n.id, 0L) < 3000;
    }

    public NodeInfo findNodeById(String nodeId) {
        return ring.stream()
                .filter(n -> n.id.equals(nodeId))
                .findFirst()
                .orElse(null);
    }

    public NodeInfo findNextAlive() {
        List<NodeInfo> sorted = ring.stream()
                .sorted(Comparator.comparing(n -> n.id))
                .toList();

        boolean foundSelf = false;
        for (NodeInfo n : sorted) {
            if (n.id.equals(id)) {
                foundSelf = true;
                continue;
            }
            if (foundSelf && isAlive(n)) return n;
        }
        for (NodeInfo n : sorted) {
            if (n.id.equals(id)) break;
            if (isAlive(n)) return n;
        }
        return null;
    }

    // ================= QUORUM / CAP THEOREM =================
    public int getQuorumSize() {
        return ring.size() / 2 + 1;
    }

    public int getAliveNodeCount() {
        return (int) ring.stream().filter(this::isAlive).count();
    }

    public boolean hasQuorum() {
        int alive = getAliveNodeCount();
        int quorum = getQuorumSize();
        boolean result = alive >= quorum;
        if (!result) {
            System.out.println("\u001B[31m" + id + " ⚠️  NO QUORUM: " + alive + " alive < " + quorum + " needed\u001B[0m");
        }
        return result;
    }

    /** In cảnh báo CAP Theorem khi phát hiện partition */
    public void printCapWarning() {
        int alive = getAliveNodeCount();
        int total = ring.size();
        System.out.println("\u001B[31m╔══════════════════════════════════════════════════════════╗");
        System.out.println("║           ⚠️  CAP THEOREM - PARTITION DETECTED           ║");
        System.out.println("║                                                          ║");
        System.out.println("║  Node " + id + " chỉ thấy " + alive + "/" + total + " node (minority partition)       ║");
        System.out.println("║                                                          ║");
        System.out.println("║  Hệ thống chọn CONSISTENCY over AVAILABILITY:            ║");
        System.out.println("║  → Token bị DROP để tránh split-brain                   ║");
        System.out.println("║  → Không có node nào được chat trong partition này       ║");
        System.out.println("║  → Khi majority khôi phục, election sẽ tự chạy lại      ║");
        System.out.println("╚══════════════════════════════════════════════════════════╝\u001B[0m");
    }

    // ================= ACK =================
    public void sendWithAck(NodeInfo node, Message msg) {
        try {
            Client.send(node, msg);
        } catch (Exception e) {
            System.out.println("\u001B[31mNode " + node.id + " unreachable → skipping\u001B[0m");
        }
    }

    public void send(NodeInfo node, Message msg) {
        try {
            Client.send(node, msg);
        } catch (Exception e) {
            System.out.println("\u001B[31mSend fail to " + node.id + "\u001B[0m");
        }
    }

    public void sendWithAckTimeout(NodeInfo node, Message msg, long timeoutMs) {
        new Thread(() -> {
            try {
                tokenSentTo = node.id;
                tokenAckReceived = false;
                long startTime = System.currentTimeMillis();

                Client.send(node, msg);
                System.out.println("\u001B[36m" + id + " sent " + msg.type + " to " + node.id + ", waiting for TOKEN_ACK\u001B[0m");
                tokenSentTime = System.currentTimeMillis();

                while (System.currentTimeMillis() - startTime < timeoutMs) {
                    if (tokenAckReceived) {
                        System.out.println("\u001B[32m" + id + " received TOKEN_ACK from " + node.id + "\u001B[0m");
                        isSendingToken.set(false);
                        return;
                    }
                    Thread.sleep(50);
                }

                System.out.println("\u001B[31m" + id + " TOKEN_ACK timeout from " + node.id + ", trying next node\u001B[0m");
                NodeInfo nextNode = findNextAlive();
                if (nextNode != null && !nextNode.id.equals(id) && !nextNode.id.equals(node.id)) {
                    sendWithAckTimeout(nextNode, msg, timeoutMs);
                } else {
                    System.out.println("\u001B[33m" + id + " no other alive node, keeping token\u001B[0m");
                    isSendingToken.set(false);
                    hasToken = true;
                    currentTokenHolder = id;
                    lastTokenTime = System.currentTimeMillis();
                }

            } catch (Exception e) {
                System.out.println("\u001B[31m" + id + " error sending " + msg.type + " to " + node.id + ": " + e.getMessage() + "\u001B[0m");
                NodeInfo nextNode = findNextAlive();
                if (nextNode != null && !nextNode.id.equals(id)) {
                    sendWithAckTimeout(nextNode, msg, timeoutMs);
                } else {
                    System.out.println("\u001B[33m" + id + " no other alive node, keeping token\u001B[0m");
                    isSendingToken.set(false);
                    hasToken = true;
                    currentTokenHolder = id;
                    lastTokenTime = System.currentTimeMillis();
                }
            }
        }).start();
    }

    public void forward(Message m) {
        NodeInfo next = findNextAlive();
        if (next == null) {
            System.out.println("\u001B[31m" + id + " cannot forward, no alive node\u001B[0m");
            return;
        }
        send(next, m);
    }

    // ================= ELECTION =================
    public void startElection() {
        synchronized (this) {
            if (electionInProgress) return;
            electionInProgress = true;
        }

        if (!hasQuorum()) {
            System.out.println("\u001B[31m" + id + " cannot start election - no quorum (minority partition detected)\u001B[0m");
            printCapWarning();
            synchronized (this) { electionInProgress = false; }
            return;
        }

        Message m = new Message();
        m.type = "ELECTION";
        m.electionId = myId;
        m.from = id;
        m.initiator = id;
        m.timestamp = System.currentTimeMillis();

        NodeInfo next = findNextAlive();
        if (next == null) {
            System.out.println("\u001B[33m" + id + " alone in ring + has quorum → wins election\u001B[0m");
            synchronized (this) {
                electionInProgress = false;
                if (hasQuorum()) {
                    onReceiveToken();
                } else {
                    System.out.println("\u001B[31m" + id + " lost quorum during election - aborting\u001B[0m");
                }
            }
            return;
        }
        send(next, m);
    }

    public void handleElection(Message m) {
        synchronized (this) { electionInProgress = true; }

        new Thread(() -> {
            try { Thread.sleep(10000); } catch (InterruptedException e) {}
            synchronized (Node.this) {
                if (electionInProgress) electionInProgress = false;
            }
        }).start();

        if (m.initiator != null && m.initiator.equals(id) && m.electionId == myId) {
            synchronized (this) {
                if (hasQuorum()) {
                    System.err.println("\u001B[32m" + id + " wins election + has quorum → create TOKEN\u001B[0m");
                    electionInProgress = false;
                    onReceiveToken();
                } else {
                    System.err.println("\u001B[31m" + id + " won election but NO QUORUM - cannot create token\u001B[0m");
                    printCapWarning();
                    electionInProgress = false;
                }
            }
            return;
        }

        if (m.electionId < myId) {
            m.electionId = myId;
            m.initiator = id;
            System.err.println(id + " forwards election with higher ID: " + myId);
        }

        NodeInfo next = findNextAlive();
        if (next == null) {
            System.out.println(id + " no next node, election halts");
            return;
        }
        send(next, m);
    }

    // ================= JOIN =================
    public void join(NodeInfo bootstrap) {
        Message m = new Message();
        m.type = "JOIN";
        m.node = self;
        m.from = id;
        send(bootstrap, m);
    }

    public void handleJoin(Message m) {
        NodeInfo newNode = m.node;
        if (newNode == null || newNode.id == null) return;
        if (ring.stream().anyMatch(n -> n.id.equals(newNode.id))) return;

        System.out.println("\u001B[32mNode " + newNode.id + " joined the ring\u001B[0m");
        ring.add(newNode);
        lastSeen.put(newNode.id, System.currentTimeMillis());

        Message updateMsg = new Message();
        updateMsg.type = "UPDATE_RING";
        updateMsg.ring = new ArrayList<>(ring);
        updateMsg.from = id;
        send(newNode, updateMsg);

        broadcastRing();

        if (hasToken) {
            System.out.println("\u001B[33m" + id + " holding token while new node joined → forwarding token\u001B[0m");
            forwardToken();
        }
    }

    // ================= LEAVE =================
    public void leave() {
        if (hasToken) {
            System.out.println("\u001B[33m" + id + " leaving while holding token → forward first\u001B[0m");
            hasToken = false;
            currentTokenHolder = null;
            Message token = new Message();
            token.type = "TOKEN";
            token.from = id;
            token.timestamp = System.currentTimeMillis();
            NodeInfo next = findNextAlive();
            if (next != null) send(next, token);
        }

        Message m = new Message();
        m.type = "LEAVE";
        m.node = self;
        m.from = id;
        broadcast(m);
        ring.removeIf(n -> n.id.equals(id));
    }

    public void handleLeave(Message m) {
        NodeInfo leaving = m.node;
        if (leaving == null || leaving.id == null) return;
        System.out.println("\u001B[31mNode " + leaving.id + " left the ring\u001B[0m");

        if (leaving.id.equals(id)) {
            System.out.println("\u001B[33m" + id + " detected own leave message\u001B[0m");
            return;
        }

        ring.removeIf(n -> n.id.equals(leaving.id));
        lastSeen.remove(leaving.id);
        broadcastRing();
    }

    // ================= UPDATING =================
    public void broadcastRing() {
        Message m = new Message();
        m.type = "UPDATE_RING";
        m.ring = new ArrayList<>(ring);
        m.from = id;
        broadcast(m);
    }

    public void handleUpdatering(Message m) {
        if (m.ring == null) return;
        System.out.println("\u001B[33m" + id + " updating ring...\u001B[0m");
        ring.clear();
        ring.addAll(m.ring);

        for (NodeInfo n : ring) {
            if (!n.id.equals(id) && !lastSeen.containsKey(n.id)) {
                lastSeen.put(n.id, System.currentTimeMillis());
            }
        }
    }

    // ================= BROADCAST =================
    public void broadcast(Message m) {
        for (NodeInfo n : ring) {
            if (!n.id.equals(id)) send(n, m);
        }
    }
}
