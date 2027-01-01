package puregero.multipaper.server.cluster;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.SocketChannel;
import puregero.multipaper.mastermessagingprotocol.ClusterProtocol;
import puregero.multipaper.mastermessagingprotocol.ClusterProtocol.State;
import puregero.multipaper.mastermessagingprotocol.MessageBootstrap;
import puregero.multipaper.mastermessagingprotocol.messages.masterbound.MasterBoundClusterMessage;
import puregero.multipaper.mastermessagingprotocol.messages.masterbound.MasterBoundMessage;
import puregero.multipaper.mastermessagingprotocol.messages.masterbound.MasterBoundProtocol;
import puregero.multipaper.mastermessagingprotocol.messages.serverbound.ServerBoundClusterMessage;
import puregero.multipaper.mastermessagingprotocol.messages.serverbound.ServerBoundMessage;
import puregero.multipaper.mastermessagingprotocol.messages.serverbound.ServerBoundProtocol;

import java.io.DataInputStream;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The connection of this master to another one: asks for its state, and copies it while it is the active one. */
final class PeerConnection {

    private final String address;
    private final String host;
    private final int port;
    private final MessageBootstrap<ServerBoundMessage, MasterBoundMessage> bootstrap;
    private volatile SocketChannel channel;
    private volatile State state;
    private volatile long lastAnswer;
    private volatile boolean connecting;
    private boolean refused;
    private volatile boolean myself;
    private volatile Handler followed;

    PeerConnection(String address) {
        this.address = address;
        int colon = address.lastIndexOf(':');
        host = colon < 0 ? address : address.substring(0, colon);
        port = colon < 0 ? puregero.multipaper.server.MultiPaperServer.DEFAULT_PORT : Integer.parseInt(address.substring(colon + 1));
        bootstrap = new MessageBootstrap<>(new ServerBoundProtocol(), new MasterBoundProtocol(), channel -> channel.pipeline().addLast(new Handler(channel)));
    }

    State state() {
        return state;
    }

    boolean isReachable() {
        return channel != null && state != null && System.currentTimeMillis() - lastAnswer < MasterConfig.timeoutMillis;
    }

    void tick() {
        SocketChannel current = channel;
        if (current != null && state != null && System.currentTimeMillis() - lastAnswer > MasterConfig.timeoutMillis * 2) {
            current.close(); // silent for too long, try a new connection
        } else if (current != null && state != null) {
            send(current, ClusterProtocol.STATUS_REQUEST, out -> { });
        } else if (current == null && !connecting) {
            connecting = true;
            bootstrap.connectTo(host, port).addListener(future -> {
                if (!future.isSuccess()) {
                    connecting = false; // else it ends with the login or with the connection
                }
            });
        }
    }

    /** Whether the list of the others contains the address of this master itself. */
    boolean isMyself() {
        return myself;
    }

    /**
     * @param backup where files go that this master has and the other one does not
     * @param keepReplaced whether files that the other one has in another version go there too
     */
    void follow(File backup, boolean keepReplaced) {
        SocketChannel current = channel;
        if (current != null && current.pipeline().last() instanceof Handler handler) {
            handler.receiver = new Replication.Receiver(backup, keepReplaced);
            followed = handler;
            send(current, ClusterProtocol.REPLICATE, out -> { });
        }
    }

    boolean isFollowed() {
        Handler handler = followed;
        return handler != null && handler.own == channel;
    }

    /** Each copy has its own connection, nothing of an old one can get into a new one. */
    void unfollow() {
        Handler handler = followed;
        if (handler != null) {
            handler.own.close();
        }
    }

    /** Whether everything that came from this master has been written. */
    boolean isIdle() {
        Handler handler = followed;
        return handler == null || handler.files.isTerminated();
    }

    void requestVote(long term, long epoch, boolean hasData) {
        SocketChannel current = channel;
        if (current != null) {
            send(current, ClusterProtocol.VOTE_REQUEST, out -> {
                out.writeLong(term);
                out.writeLong(epoch);
                out.writeBoolean(hasData);
            });
        }
    }

    private static void send(SocketChannel channel, byte type, ClusterProtocol.Writer writer) {
        channel.writeAndFlush(new MasterBoundClusterMessage(ClusterProtocol.message(type, writer)));
    }

    @Override
    public String toString() {
        return address;
    }

    private final class Handler extends SimpleChannelInboundHandler<ServerBoundMessage> {
        private final SocketChannel own;
        private final byte[] nonce = ClusterProtocol.nonce();
        private final ExecutorService files = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "MultiPaper-Standby");
            thread.setDaemon(true);
            return thread;
        });
        private boolean loggedIn;
        private volatile Replication.Receiver receiver;
        private boolean reported;
        private boolean failed;

        private Handler(SocketChannel own) {
            this.own = own;
        }

        @Override
        public void channelActive(ChannelHandlerContext context) {
            send(own, ClusterProtocol.HANDSHAKE, out -> {
                ClusterProtocol.writeBytes(out, nonce);
                out.writeByte(ClusterProtocol.KIND_MASTER);
                out.writeUTF(MasterCluster.state().id());
                out.writeLong(0);
            });
            context.executor().schedule(() -> {
                if (!loggedIn) {
                    own.close();
                }
            }, MasterConfig.timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        @Override
        protected void channelRead0(ChannelHandlerContext context, ServerBoundMessage message) throws Exception {
            if (!(message instanceof ServerBoundClusterMessage cluster)) {
                return;
            }
            DataInputStream in = ClusterProtocol.read(cluster.payload);
            byte type = in.readByte();
            if (type == ClusterProtocol.STATUS) {
                byte[] masterNonce = ClusterProtocol.readBytes(in);
                byte[] proof = ClusterProtocol.readBytes(in);
                if (!loggedIn) {
                    if (!ClusterProtocol.matches(ClusterProtocol.masterProof(MasterConfig.password, nonce, masterNonce), proof)) {
                        if (!refused) {
                            refused = true;
                            System.out.println("[MultiPaperMaster] Master " + address + " has another password, ignoring it");
                        }
                        own.close();
                        return;
                    }
                    loggedIn = true;
                    refused = false;
                    send(own, ClusterProtocol.LOGIN, out -> ClusterProtocol.writeBytes(out, ClusterProtocol.clientProof(MasterConfig.password, nonce, masterNonce, MasterCluster.state().id())));
                    channel = own;
                    connecting = false;
                }
                state = State.read(in);
                if (state.id().equals(MasterCluster.state().id())) {
                    myself = true;
                    own.close();
                }
                lastAnswer = System.currentTimeMillis();
            } else if (type == ClusterProtocol.VOTE && loggedIn) {
                MasterCluster.voted(PeerConnection.this, in.readLong());
            } else if (type == ClusterProtocol.OPERATION && loggedIn && receiver != null) {
                lastAnswer = System.currentTimeMillis();
                files.execute(() -> apply(in));
            }
        }

        private void apply(DataInputStream in) {
            if (failed) {
                return;
            }
            try {
                long sequence = in.readLong();
                byte operation = in.readByte();
                if (operation == Replication.EPOCH) {
                    MasterCluster.learn(in.readLong());
                } else if (operation == Replication.COMPLETE) {
                    MasterCluster.copyComplete(PeerConnection.this, in.readLong());
                } else {
                    receiver.apply(operation, in);
                }
                send(own, ClusterProtocol.ACKNOWLEDGE, out -> out.writeLong(sequence));
                for (String next; (next = receiver.nextWanted()) != null; ) {
                    String wanted = next;
                    send(own, ClusterProtocol.WANT, out -> out.writeUTF(wanted));
                }
                if (!reported && receiver.isComplete()) {
                    reported = true;
                    send(own, ClusterProtocol.SYNCED, out -> { });
                }
            } catch (Throwable e) {
                // Never confirm what is not on disk: start over with a new copy
                failed = true;
                e.printStackTrace();
                own.close();
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext context) {
            if (!loggedIn) {
                connecting = false;
            }
            files.shutdown(); // what has arrived is still written
            if (channel == own) {
                channel = null;
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
            if (cause instanceof SecurityException && !refused) {
                refused = true;
                System.out.println("[MultiPaperMaster] Master " + address + ": " + cause.getMessage());
            }
            own.close();
        }
    }
}
