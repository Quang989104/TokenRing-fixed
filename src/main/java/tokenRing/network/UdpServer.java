package tokenRing.network;

import java.net.DatagramPacket;
import java.net.DatagramSocket;

import tokenRing.core.Node;
import tokenRing.model.Message;

public class UdpServer extends Thread {
    public Node node;

    public UdpServer(Node node) {
        this.node = node;
    }

    @Override
    public void run() {
        try (DatagramSocket socket = new DatagramSocket(node.self.port + 10000)) {
            System.out.println("Node " + node.id + " UDP listening on port " + (node.self.port + 10000));

            byte[] buffer = new byte[2048];

            while (true) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);

                String json = new String(packet.getData(), 0, packet.getLength());
                Message m = Message.fromJson(json);

                if (m != null && m.from != null && "HEARTBEAT".equals(m.type)) {
                    node.lastSeen.put(m.from, System.currentTimeMillis());

                    if ("HAS_TOKEN".equals(m.payload)) {
                        node.lastTokenTime = System.currentTimeMillis();
                        // Cập nhật ai đang cầm token từ heartbeat
                        if (node.currentTokenHolder == null || !node.currentTokenHolder.equals(m.from)) {
                            node.currentTokenHolder = m.from;
                            System.out.println("\u001B[36m[" + node.id + "] 👁  Token đang ở node "
                                    + m.from + " (cập nhật từ heartbeat)\u001B[0m");
                        }
                    } else if (m.tokenHolder != null && !m.tokenHolder.isEmpty()) {
                        // Cập nhật thông tin tokenHolder từ heartbeat của node khác
                        if (node.currentTokenHolder == null || !node.currentTokenHolder.equals(m.tokenHolder)) {
                            node.currentTokenHolder = m.tokenHolder;
                        }
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
