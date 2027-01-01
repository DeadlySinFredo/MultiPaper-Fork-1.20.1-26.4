package puregero.multipaper;

import com.google.common.collect.Maps;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOption;
import io.netty.channel.epoll.EpollEventLoopGroup;
import io.netty.channel.epoll.EpollSocketChannel;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.NewChunkHolder;
import net.minecraft.core.registries.BuiltInRegistries;
import io.papermc.paper.util.MCUtil;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import puregero.multipaper.config.MultiPaperConfiguration;
import puregero.multipaper.externalserverprotocol.EntityRemovePacket;
import puregero.multipaper.externalserverprotocol.ExternalServerPacket;
import puregero.multipaper.externalserverprotocol.SendChunkPacket;
import puregero.multipaper.externalserverprotocol.EntityUpdateNBTPacket;
import puregero.multipaper.externalserverprotocol.EntityUpdateWithDependenciesPacket;
import puregero.multipaper.externalserverprotocol.SendEntitiesPacket;
import puregero.multipaper.externalserverprotocol.SendTickListPacket;
import puregero.multipaper.mastermessagingprotocol.ClusterProtocol;
import puregero.multipaper.mastermessagingprotocol.MessageBootstrap;
import puregero.multipaper.mastermessagingprotocol.datastream.InboundDataStream;
import puregero.multipaper.mastermessagingprotocol.messages.masterbound.*;
import puregero.multipaper.mastermessagingprotocol.messages.serverbound.*;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

@ChannelHandler.Sharable
public class MultiPaperConnection extends ServerBoundMessageHandler {
    // set by MinecraftServer's constructor: before that, touching MinecraftServer from a Netty thread runs its static
    // initialiser before Bootstrap and breaks the registries (1.21.11: MinecraftServer.DEMO_SETTINGS creates GameRules)
    public static volatile boolean serverCreated = false;


    private static final Logger LOGGER = LogManager.getLogger(MultiPaperConnection.class.getSimpleName());
    private static final UUID thisServersUuid = UUID.randomUUID();
    // With another master to go to there is no reason to wait for a minute
    private static final long PING_TIMEOUT = Long.getLong("multipaper.master.pingtimeout", MultiPaperConfiguration.get().masterConnection.masterAddress.contains(",") ? 10 * 1000L : 60 * 1000L);

    private final String myName;
    private final MessageBootstrap<ServerBoundMessage, MasterBoundMessage> bootstrap;
    private volatile SocketChannel channel;
    private volatile SocketChannel pending;
    private volatile boolean channelActive = false;
    private final String[] masterAddresses;
    private volatile int masterIndex = 0;
    private volatile long masterEpoch = 0;
    private volatile long newestEpoch = 0;
    private byte[] nonce;
    private String lastProblem = "";
    private long lastPingReceived;
    private final Set<MasterBoundMessage> unhandledRequests = ConcurrentHashMap.newKeySet();
    // Held while a message goes to the master or the connection changes, so that each message is sent exactly once per master
    private final Object sessionLock = new Object();
    private final java.util.Queue<Runnable> later = new java.util.ArrayDeque<>();
    private final Map<String, ExternalServer> serversMap = new ConcurrentHashMap<>();
    public String secret;
    public Map<String, byte[]> dataCache = Maps.newHashMap();
    public int port = -1;

    public MultiPaperConnection() {
        System.setProperty("multipaper.netty.threads", System.getProperty("multipaper.netty.threads", Integer.toString(Math.min(Runtime.getRuntime().availableProcessors(), 3))));
        myName = MultiPaperConfiguration.get().masterConnection.myName;
        masterAddresses = MultiPaperConfiguration.get().masterConnection.masterAddress.strip().split("[,\\s]+");
        String password = MultiPaperConfiguration.get().masterConnection.password;
        MessageBootstrap.key = password.isEmpty() ? null : puregero.multipaper.mastermessagingprotocol.secure.NoiseHandshake.key(password);
        bootstrap = new MessageBootstrap<>(new ServerBoundProtocol(), new MasterBoundProtocol(), channel -> channel.pipeline().addLast(this));
        MessageBootstrap.getEventLoopGroup().scheduleAtFixedRate(this::ping, 0, PING_TIMEOUT / 4, TimeUnit.MILLISECONDS);
        connect();
    }

    public void connect() {
        String server = masterAddresses[Math.floorMod(masterIndex, masterAddresses.length)].strip();
        if (lastProblem.isEmpty()) {
            LOGGER.info("Connecting to " + server + "...");
        }
        String[] serverParts = server.split(":");
        bootstrap.connectTo(serverParts[0], Integer.parseInt(serverParts[1])).addListener(future -> {
            if (future.cause() != null) {
                masterIndex++; // try the next one
                reconnect();
            }
        });
    }

    private void reconnect() {
        CompletableFuture.delayedExecutor(1000 / Math.min(masterAddresses.length, 4), TimeUnit.MILLISECONDS).execute(this::connect);
    }

    private void leave(SocketChannel channel, String problem) {
        if (!problem.equals(lastProblem)) {
            lastProblem = problem;
            LOGGER.warn("Master " + channel.remoteAddress() + ": " + problem);
        }
        channel.close();
    }

    @Override
    public boolean onMessage(ServerBoundMessage message) {
        if (message instanceof ServerBoundClusterMessage cluster && pending != null) {
            SocketChannel candidate = pending;
            pending = null;
            try {
                login(candidate, ClusterProtocol.read(cluster.payload));
            } catch (IOException e) {
                leave(candidate, "invalid answer: " + e);
            }
            return true;
        }
        if (message instanceof ServerBoundClusterMessage cluster) {
            try {
                java.io.DataInputStream in = ClusterProtocol.read(cluster.payload);
                if (in.readByte() == ClusterProtocol.EPOCH) {
                    // The active master goes on without one of its copies. That one must not be accepted later
                    masterEpoch = in.readLong();
                    learnEpoch(masterEpoch);
                }
            } catch (IOException e) {
                LOGGER.warn("Invalid message from the master", e);
            }
            return true;
        }
        return !channelActive;
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        leave((SocketChannel) ctx.channel(), cause instanceof SecurityException ? cause.getMessage() + " (multipaper.yml: master-connection.password)" : cause.toString());
    }

    private void login(SocketChannel candidate, java.io.DataInputStream in) throws IOException {
        String password = MultiPaperConfiguration.get().masterConnection.password;
        in.readByte();
        byte[] masterNonce = ClusterProtocol.readBytes(in);
        if (!ClusterProtocol.matches(ClusterProtocol.masterProof(password, nonce, masterNonce), ClusterProtocol.readBytes(in))) {
            leave(candidate, "it does not know the password of multipaper.yml (master-connection.password)");
            return;
        }
        ClusterProtocol.State state = ClusterProtocol.State.read(in);
        candidate.writeAndFlush(new MasterBoundClusterMessage(ClusterProtocol.message(ClusterProtocol.LOGIN, out ->
                ClusterProtocol.writeBytes(out, ClusterProtocol.clientProof(password, nonce, masterNonce, myName))))).addListener(sent -> {
            if (!sent.isSuccess()) {
                return; // the connection is gone already, the next attempt follows
            }
            if (!state.active()) {
                leave(candidate, "it is a standby, waiting for the active one");
            } else if (state.epoch() < newestEpoch) {
                leave(candidate, "it misses changes that another master has (epoch " + ClusterProtocol.describe(state.epoch()) + ", newest " + ClusterProtocol.describe(newestEpoch) + ")");
            } else {
                masterEpoch = state.epoch();
                lastProblem = "";
                startSession(candidate);
                if (ClusterProtocol.term(newestEpoch) > ClusterProtocol.term(masterEpoch)) {
                    leave(candidate, "another master has taken over in the meantime");
                    return;
                }
                learnEpoch(masterEpoch);
            }
        });
    }

    private void learnEpoch(long epoch) {
        if (epoch > newestEpoch) {
            newestEpoch = epoch;
            if (serverCreated && MinecraftServer.getServer() != null) {
                MultiPaper.broadcastPacketToExternalServers(new puregero.multipaper.externalserverprotocol.MasterEpochPacket(epoch));
            }
        }
    }

    public long getNewestEpoch() {
        return newestEpoch;
    }

    /** Another server has heard of a newer epoch. */
    public void onNewerMaster(long epoch) {
        if (epoch > newestEpoch) {
            newestEpoch = epoch;
            if (channelActive && ClusterProtocol.term(masterEpoch) < ClusterProtocol.term(epoch)) {
                LOGGER.info("Another master has taken over, leaving " + channel.remoteAddress());
                channel.close();
            }
        }
    }

    public Channel getChannel() {
        return channel;
    }

    public ExternalServer getOrCreateServer(String name) {
        return serversMap.computeIfAbsent(name, key -> new ExternalServer(key, key.equals(myName)));
    }

    public ExternalServer getMe() {
        return getOrCreateServer(myName);
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) {
        SocketChannel candidate = (SocketChannel) ctx.channel();
        pending = candidate;
        nonce = ClusterProtocol.nonce();
        candidate.writeAndFlush(new MasterBoundClusterMessage(ClusterProtocol.message(ClusterProtocol.HANDSHAKE, out -> {
            ClusterProtocol.writeBytes(out, nonce);
            out.writeByte(ClusterProtocol.KIND_SERVER);
            out.writeUTF(myName);
            out.writeLong(newestEpoch); // tells a standby that this server had an active master and has lost it
        })));
        candidate.eventLoop().schedule(() -> {
            if (pending == candidate) {
                leave(candidate, "no answer, is it older than this server?");
            }
        }, 5, TimeUnit.SECONDS);
    }

    private void startSession(SocketChannel candidate) {
        channel = candidate;
        LOGGER.info("Connected to " + channel.remoteAddress());
        channel.write(new HelloMessage(myName, thisServersUuid));

        if (port >= 0) {
            channel.write(new SetPortMessage(port));
        }

        // In the order they were made: a newer version of a file must not be overwritten by an older one
        unhandledRequests.stream().sorted(java.util.Comparator.comparingLong(MasterBoundMessage::getTransactionId)).forEach(channel::write);

        lastPingReceived = System.currentTimeMillis();

        if (serverCreated && MinecraftServer.getServer() != null && MinecraftServer.getServer().getPlayerList() != null) {
            for (ServerPlayer player : MinecraftServer.getServer().getPlayerList().players) {
                if (MultiPaper.isRealPlayer(player)) {
                    channel.write(setCallback(new PlayerConnectMessage(player.getUUID()), reply -> { })); // a new master does not know who is online
                }
            }
        }

        if (serverCreated && MinecraftServer.getServer() != null) {
            for (ServerLevel level : MinecraftServer.getServer().getAllLevels()) {
                level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolders().forEach(chunkHolder -> {
                    // keep the subscribers: what changes until all of them are back with the new master has to reach them, too many do no harm
                    channel.write(new SubscribeChunkMessage(level.getWorld().getName(), chunkHolder.chunkX, chunkHolder.chunkZ));
                    if (chunkHolder.getEntityChunk() != null) {
                        channel.write(new SubscribeEntitiesMessage(level.getWorld().getName(), chunkHolder.chunkX, chunkHolder.chunkZ));
                    }
                    if (chunkHolder.hasExternalLockRequest) {
                        channel.write(new LockChunkMessage(chunkHolder.world.getWorld().getName(), chunkHolder.chunkX, chunkHolder.chunkZ));
                    }
                });
            }
        }

        synchronized (sessionLock) {
            channelActive = true;
            java.util.List<Runnable> waiting = java.util.List.copyOf(later);
            later.clear();
            waiting.forEach(Runnable::run); // they queue up again if this connection is gone as well
        }
        channel.flush();
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        synchronized (sessionLock) {
            channelActive = false;
        }
        pending = null;
        LOGGER.info("Lost connection to " + ((SocketChannel) ctx.channel()).remoteAddress());
        masterIndex++;
        reconnect();
    }

    /** @param repeat whether an answer is expected: without one from this master the next one gets the message as well */
    private void transmit(MasterBoundMessage message, boolean repeat) {
        while (true) {
            synchronized (sessionLock) {
                if (channelActive && channel.isActive()) {
                    if (repeat) {
                        unhandledRequests.add(message);
                    }
                    channel.writeAndFlush(message);
                    return;
                }
                if (io.netty.util.internal.ThreadExecutorMap.currentExecutor() != null) {
                    // A network thread must not wait, it may be the one that brings the connection back
                    later.add(() -> transmit(message, repeat));
                    return;
                }
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                e.printStackTrace();
            }
        }
    }

    public void ping() {
        if (!channelActive) return;

        if (System.currentTimeMillis() - lastPingReceived > PING_TIMEOUT) {
            LOGGER.error("Keep-alive ping timed out after {}ms, initiating master reconnect...", System.currentTimeMillis() - lastPingReceived);
            channelActive = false;
            channel.close();
            return;
        }

        send(new PingMessage(), message -> {
            lastPingReceived = System.currentTimeMillis();
        });
    }

    public void send(MasterBoundMessage message) {
        transmit(message, false);
    }

    public void send(MasterBoundMessage message, Consumer<ServerBoundMessage> callback) {
        transmit(setCallback(message, reply -> {
            unhandledRequests.remove(message);
            callback.accept(reply);
        }), true);
    }

    public <T extends ServerBoundMessage> CompletableFuture<T> sendAndAwaitReply(MasterBoundMessage message, Class<T> expectedClass) {
        CompletableFuture<T> future = new CompletableFuture<>();

        send(message, reply -> {
            try {
                future.complete((T) reply);
            } catch (ClassCastException e) {
                e.printStackTrace();
            }
        });

        return future;
    }

    public Map<String, ExternalServer> getServersMap() {
        return serversMap;
    }

    public void setPort(int port) {
        if (!MultiPaperConfiguration.get().masterConnection.advertiseToBuiltInProxy) {
            return;
        }
        this.port = port;
        send(new SetPortMessage(port));
    }

    @Override
    public void handle(ServerInfoUpdateMessage message) {
        ExternalServer server = serversMap.computeIfAbsent(message.name, key -> new ExternalServer(key, key.equals(myName)));
        server.setAverageTickTime(message.averageTickTime);
        server.setTps(message.tps);
        server.setLastAlive(System.currentTimeMillis());
    }

    @Override
    public void handle(SetSecretMessage message) {
        secret = message.secret;
    }

    @Override
    public void handle(ServerStartedMessage message) {
        if (!serverCreated || MinecraftServer.getServer() == null) {
            return;
        }

        LOGGER.info("Connecting to external server " + message.host + ":" + message.port + "...");

        ExternalServerConnection externalServerConnection = new ExternalServerConnection();

        Bootstrap bootstrap = new Bootstrap();
        bootstrap.option(ChannelOption.SO_KEEPALIVE, true);
        bootstrap.handler(externalServerConnection);
        bootstrap.group(MessageBootstrap.getEventLoopGroup());

        if (MessageBootstrap.getEventLoopGroup() instanceof EpollEventLoopGroup) {
            bootstrap.channel(EpollSocketChannel.class);
        } else {
            bootstrap.channel(NioSocketChannel.class);
        }

        bootstrap.connect(message.host, message.port).addListener(future -> {
            if (future.isSuccess()) {
                externalServerConnection.sendMinecraftHandshake(message.host, secret, message.port);
            } else if (future.cause() != null) {
                future.cause().printStackTrace();
            }
        });
    }

    private static void sendChunkData(ExternalServer server, Supplier<ExternalServerPacket> data) {
        ExternalServerPacket packet;
        try {
            packet = data.get();
        } catch (RuntimeException e) {
            // The main thread may change the chunk while we read it. Read it there again, the change of the owner must not get lost
            MultiPaper.runSync(() -> server.getConnection().send(data.get()));
            return;
        }
        server.getConnection().send(packet);
    }

    @Override
    public void handle(SetChunkOwnerMessage message) {
        ExternalServer server = message.owner.isEmpty() ? null : getOrCreateServer(message.owner);

        NewChunkHolder newChunkHolder = MultiPaper.getChunkHolder(message.world, message.cx, message.cz);
        if (newChunkHolder != null) {
            if (newChunkHolder.externalOwner != null && newChunkHolder.externalOwner.isMe() && server != null && !server.isMe()) {
                if (newChunkHolder.getCurrentChunk() instanceof LevelChunk levelChunk) {
                    sendChunkData(server, () -> new SendEntitiesPacket(levelChunk));
                    sendChunkData(server, () -> new SendTickListPacket(levelChunk));
                } else {
                    LOGGER.warn("Chunk " + message.cx + ", " + message.cz + " in world " + message.world + " is not a level chunk, but we own it and want to send tick list to " + server.getName());
                }
            }
            if (server != null && server.isMe()) {
                // Wait a bit for extra data to arrive before ticking the chunk
                newChunkHolder.externalOwner = null;
                MultiPaper.runSync(() -> newChunkHolder.externalOwner = server);
            } else if (server != null) {
                newChunkHolder.externalOwner = server;
                MultiPaper.runSync(() -> {
                    if (newChunkHolder.getCurrentChunk() instanceof LevelChunk levelChunk) {
                        levelChunk.blockTicks.removeIf(tick -> true);
                        levelChunk.fluidTicks.removeIf(tick -> true);
                    }
                });
            } else {
                newChunkHolder.externalOwner = null;
            }
            if (server != null && newChunkHolder.getCurrentChunk() != null && newChunkHolder.getCurrentChunk().getPersistedStatus() != ChunkStatus.FULL) {
                // A server has locked the chunk, which means their chunk must be full.
                // Let's redownload their full copy
                SendChunkPacket.forceChunkUnsafeUnload(message.world, message.cx, message.cz);
            }
        }

    }

    @Override
    public void handle(AddChunkSubscriberMessage message) {
        ExternalServer server = getOrCreateServer(message.server);

        MultiPaper.runSync(() -> {
            NewChunkHolder newChunkHolder = MultiPaper.getChunkHolder(message.world, message.cx, message.cz);
            if (newChunkHolder != null) {
                newChunkHolder.externalSubscribers.add(server);
            } else {
                LOGGER.warn("Received AddChunkSubscriberMessage for unloaded chunk " + message.world + " " + message.cx + " " + message.cz);
            }
        });
    }

    @Override
    public void handle(RemoveChunkSubscriberMessage message) {
        ExternalServer server = getOrCreateServer(message.server);

        MultiPaper.runSync(() -> {
            NewChunkHolder newChunkHolder = MultiPaper.getChunkHolder(message.world, message.cx, message.cz);
            if (newChunkHolder != null) {
                newChunkHolder.externalSubscribers.remove(server);
            } else {
                LOGGER.warn("Received RemoveChunkSubscriberMessage for unloaded chunk " + message.world + " " + message.cx + " " + message.cz);
            }
        });
    }

    @Override
    public void handle(ChunkSubscribersSyncMessage message) {
        ExternalServer ownerServer = message.owner.isEmpty() ? null : getOrCreateServer(message.owner);
        HashSet<ExternalServer> servers = new HashSet<>();
        for (String server : message.subscribers) {
            servers.add(getOrCreateServer(server));
        }

        MultiPaper.runSync(() -> {
            NewChunkHolder newChunkHolder = MultiPaper.getChunkHolder(message.world, message.cx, message.cz);
            if (newChunkHolder != null) {
                newChunkHolder.externalOwner = ownerServer;
                newChunkHolder.externalSubscribers.clear();
                newChunkHolder.externalSubscribers.addAll(servers);
            } else {
                LOGGER.warn("Received ChunkSubscribersSyncMessage for unloaded chunk " + message.world + " " + message.cx + " " + message.cz);
            }
        });
    }

    @Override
    public void handle(ServerChangedChunkStatusMessage message) {
        ExternalServer server = getOrCreateServer(message.server);
        ChunkStatus status = BuiltInRegistries.CHUNK_STATUS.getValue(Identifier.parse(message.status));

        if (!server.isMe()) {
            NewChunkHolder holder = MultiPaper.getChunkHolder(message.world, message.cx, message.cz);
            if (holder == null) {
                LOGGER.warn("Received a chunk change status notification for an unloaded chunk " + message.world + ";" + message.cx + ";" + message.cz + " from " + server.getName());
            } else if (holder.getCurrentChunk() != null && !holder.getCurrentChunk().getPersistedStatus().isOrAfter(status)) {
                SendChunkPacket.forceChunkUnsafeUnload(message.world, message.cx, message.cz);
            }
        }
    }

    @Override
    public void handle(DataUpdateMessage message) {
        String pathStr = message.path;
        File path = new File(pathStr);
        String file = path.getName().substring(0, path.getName().length() - 4); // Remove .dat suffix
        while (!path.getParentFile().equals(new File(".")) && !path.getParentFile().equals(path)) {
            path = path.getParentFile();
        }

        // Clear the data from the world's data cache
        final File finalPath = path;
        MultiPaper.runSync(() -> {
            World world = Bukkit.getWorld(finalPath.getName());
            if (world == null) {
                LOGGER.warn("Unknown world '" + finalPath.getName() + "' in path " + pathStr + " for clearData");
                return;
            }

            if (((CraftWorld) world).getHandle().getDataStorage().cache.remove(file) != null || dataCache.containsKey(file)) {
                dataCache.put(file, message.data);
            }
        });
    }

    @Override
    public void handle(AddEntitySubscriberMessage message) {
        ExternalServer server = getOrCreateServer(message.server);

        MultiPaper.runSync(() -> {
            NewChunkHolder newChunkHolder = MultiPaper.getChunkHolder(message.world, message.cx, message.cz);
            if (newChunkHolder != null) {
                newChunkHolder.externalEntitiesSubscribers.add(server);
            } else {
                LOGGER.warn("Received an entities subscribe notification for an unloaded chunk " + message.world + ";" + message.cx + ";" + message.cz);
            }
        });

        MCUtil.scheduleTask(2, () -> {
            NewChunkHolder newChunkHolder = MultiPaper.getChunkHolder(message.world, message.cx, message.cz);
            if (newChunkHolder != null) {
                ChunkEntitySlices chunkEntities = newChunkHolder.getEntityChunk();
                if (chunkEntities != null) {
                    // Send players' vehicles and passengers to the new subscriber
                    Set<Entity> rootVehiclesToSend = new HashSet<>();
                    for (Entity entity : chunkEntities.entities) {
                        Entity controllingPassenger = MultiPaperEntitiesHandler.getControllingPassenger(entity.getRootVehicle());
                        if (MultiPaper.isRealPlayer(controllingPassenger) && controllingPassenger != entity) {
                            rootVehiclesToSend.add(entity.getRootVehicle());
                        }
                    }
                    rootVehiclesToSend.forEach(entity -> EntityUpdateWithDependenciesPacket.sendVehicleAndPassengersPacketsRecursivelyToServers(entity, List.of(server)));
                }
            }
        });
    }

    @Override
    public void handle(RemoveEntitySubscriberMessage message) {
        ExternalServer server = getOrCreateServer(message.server);

        MultiPaper.runSync(() -> {
            NewChunkHolder newChunkHolder = MultiPaper.getChunkHolder(message.world, message.cx, message.cz);
            if (newChunkHolder != null) {
                newChunkHolder.externalEntitiesSubscribers.remove(server);
            } else {
                LOGGER.warn("Received an entities unsubscribe notification for an unloaded chunk " + message.world + ";" + message.cx + ";" + message.cz);
            }
        });
    }

    @Override
    public void handle(EntitySubscribersSyncMessage message) {
        HashSet<ExternalServer> servers = new HashSet<>();
        for (String subscriber : message.subscribers) {
            servers.add(getOrCreateServer(subscriber));
        }

        MultiPaper.runSync(() -> {
            NewChunkHolder newChunkHolder = MultiPaper.getChunkHolder(message.world, message.cx, message.cz);
            if (newChunkHolder != null) {
                newChunkHolder.externalEntitiesSubscribers.clear();
                newChunkHolder.externalEntitiesSubscribers.addAll(servers);
            } else {
                LOGGER.warn("Received an entities subscribe sync notification for an unloaded chunk " + message.world + ";" + message.cx + ";" + message.cz);
            }
        });
    }

    @Override
    public void handle(ShutdownMessage message) {
        Bukkit.shutdown();
    }

    @Override
    public void handle(FileContentMessage message) {
        File file = new File(message.path);
        File fileTemp;
        if (file.getParentFile() != null) {
            file.getParentFile().mkdirs();
            fileTemp = new File(file.getParentFile(), "." + file.getName() + "." + Double.toString(Math.random()).substring(2, 7) + ".tmp");
        } else {
            fileTemp = new File("." + file.getName() + "." + Double.toString(Math.random()).substring(2, 7) + ".tmp");
        }

        try {
            InboundDataStream dataStream = MultiPaper.getConnection().getDataStreamManager().createInboundDataStream(MultiPaper.getConnection().getChannel(), message.streamId);
            dataStream.copyToAsync(new FileOutputStream(fileTemp)).addListener(future2 -> {
                if (future2.cause() != null) {
                    future2.cause().printStackTrace();
                }

                fileTemp.setLastModified(message.lastModified);

                synchronized (MultiPaperFileSyncer.pathsBeingModified) {
                    MultiPaperFileSyncer.pathsBeingModified.add(message.path);
                }

                if (!fileTemp.renameTo(file) && fileTemp.isFile()) {
                    file.delete();
                    if (!fileTemp.renameTo(file)) {
                        LOGGER.warn("Failed to rename " + fileTemp.getPath() + " to " + file.getPath());
                    }
                }

                if (MultiPaperConfiguration.get().syncSettings.files.logFileSyncs) {
                    LOGGER.info("Downloaded synced file " + file.getPath() + " (" + (file.length() + 1023) / 1024 + "KB)");
                }
            });
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}
