package spike;

import reactor.netty.DisposableServer;
import reactor.netty.tcp.TcpServer;

public final class NettyEchoServer {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        DisposableServer server = TcpServer.create()
                .port(port)
                .handle((in, out) -> out.send(in.receive().retain()))
                .bindNow();
        System.out.println("netty-echo listening " + port);
        server.onDispose().block();
    }
}
