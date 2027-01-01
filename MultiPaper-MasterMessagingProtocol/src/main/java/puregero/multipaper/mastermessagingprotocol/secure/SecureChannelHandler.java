package puregero.multipaper.mastermessagingprotocol.secure;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import puregero.multipaper.mastermessagingprotocol.MessageLengthDecoder;
import io.netty.util.ReferenceCountUtil;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.TimeUnit;

/**
 * Encrypts a connection between servers and masters. It sits between the handlers that split the stream into frames and
 * those that turn frames into messages. What is written before the other side has proven that it knows the password waits.
 */
public final class SecureChannelHandler extends ChannelDuplexHandler {

    /** Starts the first frame, so that a client without a password is recognised as one. */
    private static final byte[] MAGIC = "MPSEC1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] NOTHING = new byte[0];

    private enum Stage { FIRST, SECOND, CONFIRMATION, OPEN, FAILED }

    private record Waiting(Object message, ChannelPromise promise) {
    }

    private final boolean initiator;
    private final byte[] key;
    private final Queue<Waiting> waiting = new ArrayDeque<>();
    private NoiseHandshake handshake;
    private NoiseHandshake.CipherState sending;
    private NoiseHandshake.CipherState receiving;
    private Stage stage;

    /** @param initiator true for the side that opened the connection */
    public SecureChannelHandler(boolean initiator, byte[] key) {
        this.initiator = initiator;
        this.key = key;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext context) {
        if (context.channel().isActive()) {
            start(context);
        }
    }

    @Override
    public void channelActive(ChannelHandlerContext context) {
        start(context);
        context.fireChannelActive();
    }

    private synchronized void start(ChannelHandlerContext context) {
        if (stage != null) {
            return;
        }
        limiter(context, decoder -> decoder.limit(4096));
        try {
            handshake = new NoiseHandshake(initiator, MAGIC, key);
            stage = initiator ? Stage.SECOND : Stage.FIRST;
            if (initiator) {
                context.writeAndFlush(Unpooled.wrappedBuffer(MAGIC, handshake.write(NOTHING)));
            }
        } catch (GeneralSecurityException e) {
            fail(context, e.toString());
        }
        context.executor().schedule(() -> {
            synchronized (this) {
                if (stage != Stage.OPEN && stage != Stage.FAILED) {
                    fail(context, "no encrypted login within 10 seconds");
                }
            }
        }, 10, TimeUnit.SECONDS);
    }

    @Override
    public synchronized void channelRead(ChannelHandlerContext context, Object message) {
        if (!(message instanceof ByteBuf frame)) {
            context.fireChannelRead(message);
            return;
        }
        byte[] data = ByteBufUtil.getBytes(frame);
        frame.release();
        try {
            switch (stage) {
                case FIRST -> {
                    if (data.length < MAGIC.length || !java.util.Arrays.equals(data, 0, MAGIC.length, MAGIC, 0, MAGIC.length)) {
                        fail(context, "it does not use a password");
                        return;
                    }
                    handshake.read(java.util.Arrays.copyOfRange(data, MAGIC.length, data.length));
                    context.writeAndFlush(Unpooled.wrappedBuffer(handshake.write(NOTHING)));
                    open();
                    stage = Stage.CONFIRMATION;
                }
                case SECOND -> {
                    handshake.read(data);
                    open();
                    context.write(Unpooled.wrappedBuffer(sending.encrypt(NOTHING, NOTHING)));
                    release(context);
                }
                case CONFIRMATION -> {
                    receiving.decrypt(NOTHING, data);
                    release(context);
                }
                case OPEN -> {
                    byte[] plain = receiving.decrypt(NOTHING, data);
                    // the zstd decompression between the servers only takes direct buffers
                    context.fireChannelRead(context.alloc().directBuffer(plain.length).writeBytes(plain));
                }
                case FAILED -> { }
            }
        } catch (GeneralSecurityException e) {
            fail(context, stage == Stage.OPEN ? "a message was changed on its way" : "it has another password");
        }
    }

    private void open() throws GeneralSecurityException {
        NoiseHandshake.CipherState[] ciphers = handshake.split();
        sending = ciphers[0];
        receiving = ciphers[1];
        handshake = null;
    }

    private void release(ChannelHandlerContext context) throws GeneralSecurityException {
        stage = Stage.OPEN;
        limiter(context, MessageLengthDecoder::unlimit);
        for (Waiting next; (next = waiting.poll()) != null; ) {
            seal(context, next.message, next.promise);
        }
        context.flush();
    }

    @Override
    public synchronized void write(ChannelHandlerContext context, Object message, ChannelPromise promise) throws Exception {
        if (stage == Stage.OPEN) {
            seal(context, message, promise);
        } else if (stage == Stage.FAILED) {
            ReferenceCountUtil.release(message);
            promise.tryFailure(new java.nio.channels.ClosedChannelException());
        } else {
            waiting.add(new Waiting(message, promise));
        }
    }

    private void seal(ChannelHandlerContext context, Object message, ChannelPromise promise) throws GeneralSecurityException {
        ByteBuf frame = (ByteBuf) message;
        byte[] plain = ByteBufUtil.getBytes(frame);
        frame.release();
        context.write(Unpooled.wrappedBuffer(sending.encrypt(NOTHING, plain)), promise);
    }

    private void fail(ChannelHandlerContext context, String reason) {
        stage = Stage.FAILED;
        context.fireExceptionCaught(new SecurityException("Encrypted login failed: " + reason));
        context.close();
        drop();
    }

    @Override
    public synchronized void channelInactive(ChannelHandlerContext context) {
        boolean early = stage != Stage.OPEN && stage != Stage.FAILED;
        stage = Stage.FAILED;
        drop();
        if (early && initiator) {
            context.fireExceptionCaught(new SecurityException("Encrypted login failed: the other side hung up, does it have a password?"));
        }
        context.fireChannelInactive();
    }

    private static void limiter(ChannelHandlerContext context, java.util.function.Consumer<MessageLengthDecoder> action) {
        MessageLengthDecoder decoder = context.pipeline().get(MessageLengthDecoder.class);
        if (decoder != null) {
            action.accept(decoder);
        }
    }

    private void drop() {
        for (Waiting next; (next = waiting.poll()) != null; ) {
            ReferenceCountUtil.release(next.message);
            next.promise.tryFailure(new java.nio.channels.ClosedChannelException());
        }
    }
}
