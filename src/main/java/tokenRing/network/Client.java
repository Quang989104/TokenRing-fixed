package tokenRing.network;

import java.io.PrintWriter;
import java.net.Socket;
import tokenRing.model.Message;
import tokenRing.model.NodeInfo;

public class Client {
    public static void send(NodeInfo node, Message msg) throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new java.net.InetSocketAddress(node.host, node.port), 1000);
            try (PrintWriter out = new PrintWriter(socket.getOutputStream(), true)) {
                out.println(msg.toJson());
            }
        }
    }
}
