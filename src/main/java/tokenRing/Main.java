package tokenRing;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

import tokenRing.core.Node;
import tokenRing.model.NodeInfo;

public class Main {
    public static void main(String[] args) throws Exception {

        String id = args[0];
        String configPath = args.length > 1 ? args[1] : "nodes.config";

        List<NodeInfo> ring = loadRingConfig(configPath);

        if (ring.isEmpty()) {
            System.err.println("No nodes configured in " + configPath);
            System.exit(1);
        }

        NodeInfo self = ring.stream()
                .filter(n -> n.id.equals(id))
                .findFirst()
                .orElse(null);

        if (self == null) {
            System.err.println("Node " + id + " not found in " + configPath);
            System.exit(1);
        }

        int myId = id.charAt(0); // A=65, B=66...

        long holdDelay = 50000; // default
        for (int i = 2; i < args.length - 1; i++) {
            if (args[i].equals("--delay")) {
                try {
                    holdDelay = Long.parseLong(args[i + 1]);
                    System.out.println("[Config] Token hold delay: " + holdDelay + "ms");
                } catch (NumberFormatException e) {
                    System.err.println("Invalid --delay value, using default");
                }
            }
        }

        Node node = new Node(id, myId, self, ring);
        node.holdDelay = holdDelay;
        node.start();

        node.lastTokenTime = System.currentTimeMillis();

        // ==================== CHAT STDIN ====================
        System.out.println("\n\u001B[36m╔════════════════════════════════════════════════════════╗");
        System.out.println("║             TOKEN RING CHAT - NODE " + id + "                   ║");
        System.out.println("║                                                          ║");
        System.out.println("║  Lệnh:                                                   ║");
        System.out.println("║   chat <nội dung>  → Gửi (chỉ khi đang cầm token)        ║");
        System.out.println("║   next             → Chuyển token ngay                   ║");
        System.out.println("║   logs             → Xem log tin nhắn pending             ║");
        System.out.println("║   token            → Xem ai đang cầm token               ║");
        System.out.println("╚════════════════════════════════════════════════════════╝\u001B[0m\n");

        Thread chatThread = new Thread(() -> {
            Scanner scanner = new Scanner(System.in);
            while (scanner.hasNextLine()) {
                String line = scanner.nextLine().trim();
                if (line.isEmpty()) continue;

                if (line.equalsIgnoreCase("next")) {
                    node.submitInput("next");

                } else if (line.equalsIgnoreCase("logs")) {
                    // Hiển thị pending log
                    List<String> logs = node.pendingChatLog;
                    if (logs.isEmpty()) {
                        System.out.println("\u001B[36m[Logs] Không có tin nhắn pending.\u001B[0m");
                    } else {
                        System.out.println("\u001B[33m[Logs] Danh sách tin nhắn bị log (chưa gửi):\u001B[0m");
                        for (int i = 0; i < logs.size(); i++) {
                            System.out.println("\u001B[33m  [" + (i+1) + "] " + logs.get(i) + "\u001B[0m");
                        }
                    }

                } else if (line.equalsIgnoreCase("token")) {
                    // Hiển thị ai đang cầm token
                    if (node.hasToken) {
                        System.out.println("\u001B[32m[Token] 🎫 Node " + node.id + " đang cầm token (CHÍNH MÌNH)\u001B[0m");
                    } else {
                        String holder = node.currentTokenHolder;
                        System.out.println("\u001B[36m[Token] 👁  Token đang ở node: "
                                + (holder != null ? holder : "không rõ (chờ heartbeat)")
                                + "\u001B[0m");
                    }

                } else if (line.toLowerCase().startsWith("chat ")) {
                    String payload = line.substring(5).trim();
                    if (payload.isEmpty()) {
                        System.out.println("\u001B[31m[Chat] ❌ Nội dung không được để trống.\u001B[0m");
                    } else {
                        node.submitInput(line);
                    }

                } else {
                    System.out.println("\u001B[31m[Chat] ❌ Lệnh không hợp lệ.");
                    System.out.println("[Chat]    chat <nội dung>  → gửi tin nhắn cho cả nhóm");
                    System.out.println("[Chat]    next             → bỏ qua, chuyển token ngay");
                    System.out.println("[Chat]    logs             → xem tin nhắn bị pending");
                    System.out.println("[Chat]    token            → xem ai đang cầm token\u001B[0m");
                }
            }
        });
        chatThread.setDaemon(true);
        chatThread.start();
    }

    static List<NodeInfo> loadRingConfig(String path) {
        List<NodeInfo> nodes = new ArrayList<>();
        try {
            Files.lines(Paths.get(path))
                    .filter(line -> !line.trim().isEmpty() && !line.startsWith("#"))
                    .forEach(line -> {
                        String[] parts = line.split(",");
                        if (parts.length == 3) {
                            nodes.add(new NodeInfo(
                                     parts[0].trim(),
                                     parts[1].trim(),
                                     Integer.parseInt(parts[2].trim())
                            ));
                        }
                    });
        } catch (Exception e) {
            System.err.println("Error reading config file: " + e.getMessage());
        }
        return nodes;
    }
}
