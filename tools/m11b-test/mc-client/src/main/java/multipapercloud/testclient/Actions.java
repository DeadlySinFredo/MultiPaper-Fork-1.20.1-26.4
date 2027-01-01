package multipapercloud.testclient;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.jar.JarFile;

/**
 * What a player does besides commands: open and click containers, dig, use items, move, respawn. Everything is looked up
 * by simple name, because packages and constructors differ between the MCProtocolLib releases (1.20 to 26.4).
 *
 * <p>Input lines: {@code !use x y z}, {@code !click slot [shift]}, {@code !close}, {@code !slot n on|off} (crafter), {@code !button n} (lectern), {@code !say text} (chat), {@code !dig x y z},
 * {@code !hotbar n}, {@code !drop} (the whole held stack), {@code !move x y z}, {@code !attack entityId},
 * {@code !interact entityId}, {@code !vehicle x y z} (the boat it steers), {@code !sneak}, {@code !respawn}. Output: {@code OPEN id}, {@code CONTENT id slot=item*count ...}, {@code POS x y z},
 * {@code RESPAWN}, {@code HEALTH n}.
 */
final class Actions {

    private final Object session;
    private final Method send;
    private final Map<String, Class<?>> classes = new HashMap<>();
    private final java.util.Set<String> names = new java.util.LinkedHashSet<>();
    private volatile int container;
    private volatile int state;
    private int sequence;
    private double[] position = {0, 0, 0};
    private int chats;

    Actions(Object session, Class<?> sessionType, Class<?> packetType, Class<?> protocolType) throws Exception {
        this.session = session;
        this.send = sessionType.getMethod("send", packetType);
        for (Class<?> anchor : new Class<?>[] {packetType, protocolType}) {
            String path = anchor.getProtectionDomain().getCodeSource().getLocation().getPath();
            try (JarFile jar = new JarFile(path)) {
                jar.stream().map(e -> e.getName()).filter(n -> n.endsWith(".class")).forEach(names::add);
            }
        }
    }

    private synchronized Class<?> type(String simpleName) {
        Class<?> known = classes.get(simpleName);
        if (known == null) {
            known = Void.class;
            for (String name : names) {
                if (name.endsWith("/" + simpleName + ".class")) {
                    try {
                        known = Class.forName(name.substring(0, name.length() - 6).replace('/', '.'));
                    } catch (ClassNotFoundException e) {
                        throw new IllegalStateException(e);
                    }
                    break;
                }
            }
            classes.put(simpleName, known);
        }
        return known;
    }

    /** The first of the names the enum has: some constants were renamed. */
    private Object constant(String type, String... choices) {
        for (String name : choices) {
            for (Object value : type(type).getEnumConstants()) {
                if (((Enum<?>) value).name().equals(name)) {
                    return value;
                }
            }
        }
        throw new IllegalArgumentException(type + "." + String.join("/", choices));
    }

    /** Sends the packet with the first public constructor that takes the arguments. */
    private void send(String packet, Object... args) throws Exception {
        for (Constructor<?> constructor : type(packet).getConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            boolean fits = types.length == args.length;
            for (int i = 0; fits && i < types.length; i++) {
                fits = args[i] == null ? !types[i].isPrimitive() : types[i].isPrimitive()
                        ? types[i] == args[i].getClass().getField("TYPE").get(null) : types[i].isInstance(args[i]);
            }
            if (fits) {
                Object protocol = get(session, "getPacketProtocol");
                if (!"GAME".equals(get(protocol, "getOutboundState", "getState").toString())) {
                    System.out.println("SKIPPED " + packet); // changing servers: the vanilla client sends nothing either
                    return;
                }
                send.invoke(session, constructor.newInstance(args));
                return;
            }
        }
        throw new IllegalArgumentException("no constructor of " + packet + " takes " + java.util.Arrays.toString(args));
    }

    private int parameters(String packet) {
        int most = 0;
        for (Constructor<?> constructor : type(packet).getConstructors()) {
            most = Math.max(most, constructor.getParameterCount());
        }
        return most;
    }

    private static Object get(Object from, String... getters) throws Exception {
        for (String getter : getters) {
            try {
                return from.getClass().getMethod(getter).invoke(from);
            } catch (NoSuchMethodException next) {
                // another release names it differently
            }
        }
        throw new NoSuchMethodException(from.getClass() + " " + String.join("/", getters));
    }

    /** The block position type of the packets, whatever vector library this release uses. */
    private Object block(String x, String y, String z) throws Exception {
        for (Constructor<?> constructor : type("ServerboundPlayerActionPacket").getConstructors()) {
            if (constructor.getParameterCount() == 4) {
                return constructor.getParameterTypes()[1].getMethod("from", int.class, int.class, int.class)
                        .invoke(null, Integer.parseInt(x), Integer.parseInt(y), Integer.parseInt(z));
            }
        }
        throw new IllegalStateException("no block position type");
    }

    private static Object vector(double x, double y, double z) throws Exception {
        return Class.forName("org.cloudburstmc.math.vector.Vector3d").getMethod("from", double.class, double.class, double.class).invoke(null, x, y, z);
    }

    void command(String line) throws Exception {
        String[] words = line.substring(1).split(" +");
        switch (words[0]) {
            case "use" -> {
                Object at = block(words[1], words[2], words[3]);
                if (parameters("ServerboundUseItemOnPacket") == 9) {
                    send("ServerboundUseItemOnPacket", at, constant("Direction", "UP"), constant("Hand", "MAIN_HAND"), 0.5F, 1F, 0.5F, false, false, ++sequence);
                } else {
                    send("ServerboundUseItemOnPacket", at, constant("Direction", "UP"), constant("Hand", "MAIN_HAND"), 0.5F, 1F, 0.5F, false, ++sequence);
                }
            }
            case "click" -> {
                boolean shift = words.length > 2;
                Object action = constant(shift ? "ShiftClickItemAction" : "ClickItemAction", "LEFT_CLICK");
                send("ServerboundContainerClickPacket", container, state, Integer.parseInt(words[1]),
                        constant("ContainerActionType", shift ? "SHIFT_CLICK_ITEM" : "CLICK_ITEM"), action, null, new HashMap<Integer, Object>());
            }
            case "say" -> {
                String text = line.substring(5);
                if (parameters("ServerboundChatPacket") == 7) {
                    send("ServerboundChatPacket", text, System.currentTimeMillis(), 0L, null, 0, new java.util.BitSet(20), 0);
                } else {
                    send("ServerboundChatPacket", text, System.currentTimeMillis(), 0L, null, 0, new java.util.BitSet(20));
                }
            }
            case "button" -> send("ServerboundContainerButtonClickPacket", container, Integer.parseInt(words[1]));
            case "slot" -> send("ServerboundContainerSlotStateChangedPacket", Integer.parseInt(words[1]), container, words[2].equals("on"));
            case "close" -> send("ServerboundContainerClosePacket", container);
            case "dig" -> send("ServerboundPlayerActionPacket", constant("PlayerAction", "START_DIGGING", "START_DESTROY_BLOCK"),
                    block(words[1], words[2], words[3]), constant("Direction", "UP"), ++sequence);
            case "drop" -> send("ServerboundPlayerActionPacket", constant("PlayerAction", "DROP_ITEM_STACK", "DROP_ALL_ITEMS"),
                    block("0", "0", "0"), constant("Direction", "DOWN"), 0);
            case "hotbar" -> send("ServerboundSetCarriedItemPacket", Integer.parseInt(words[1]));
            case "move" -> {
                double x = Double.parseDouble(words[1]);
                double y = Double.parseDouble(words[2]);
                double z = Double.parseDouble(words[3]);
                position = new double[] {x, y, z};
                if (parameters("ServerboundMovePlayerPosPacket") == 5) {
                    send("ServerboundMovePlayerPosPacket", true, false, x, y, z);
                } else {
                    send("ServerboundMovePlayerPosPacket", true, x, y, z);
                }
                endTick();
            }
            case "attack" -> {
                int id = Integer.parseInt(words[1]);
                if (type("ServerboundAttackPacket") != Void.class) {
                    send("ServerboundAttackPacket", id);
                } else {
                    send("ServerboundInteractPacket", id, constant("InteractAction", "ATTACK"), false);
                }
            }
            case "interact" -> {
                int id = Integer.parseInt(words[1]);
                if (type("InteractAction") != Void.class) {
                    send("ServerboundInteractPacket", id, constant("InteractAction", "INTERACT"), constant("Hand", "MAIN_HAND"), false);
                } else {
                    send("ServerboundInteractPacket", id, constant("Hand", "MAIN_HAND"), vector(0, 0.3, 0), false);
                }
            }
            case "vehicle" -> { // the client steers a boat or a horse itself and tells the server where it is
                double x = Double.parseDouble(words[1]);
                double y = Double.parseDouble(words[2]);
                double z = Double.parseDouble(words[3]);
                if (parameters("ServerboundMoveVehiclePacket") == 5) {
                    send("ServerboundMoveVehiclePacket", x, y, z, 0F, 0F);
                } else {
                    send("ServerboundMoveVehiclePacket", vector(x, y, z), 0F, 0F, true);
                }
                endTick();
            }
            case "sneak" -> { // for a few ticks, the server only looks at it once per tick
                for (boolean on : new boolean[] {true, false}) {
                    if (parameters("ServerboundPlayerInputPacket") == 4) {
                        send("ServerboundPlayerInputPacket", 0F, 0F, false, on);
                    } else {
                        send("ServerboundPlayerInputPacket", false, false, false, false, false, on, false);
                        // 1.21.4 still goes by the older packet, which the vanilla client sends as well (gone in 1.21.6); the server ignores the entity id
                        for (Object state : type("PlayerState").getEnumConstants()) {
                            if (state.toString().equals(on ? "START_SNEAKING" : "STOP_SNEAKING")) send("ServerboundPlayerCommandPacket", 0, state);
                        }
                    }
                    endTick();
                    Thread.sleep(200);
                }
            }
            case "respawn" -> send("ServerboundClientCommandPacket", constant("ClientCommand", "RESPAWN", "PERFORM_RESPAWN"));
            default -> throw new IllegalArgumentException(line);
        }
    }

    /** The vanilla client says so 20 times a second; since 26.4 a server takes only one position in between. */
    private void endTick() throws Exception {
        Class<?> packet = type("ServerboundClientTickEndPacket");
        if (packet != Void.class) {
            send.invoke(session, packet.getField("INSTANCE").get(null));
        }
    }

    /** Answers what the vanilla client answers on its own, and returns a line to print or null. */
    String received(Object packet) throws Exception {
        switch (packet.getClass().getSimpleName()) {
            case "ClientboundPlayerPositionPacket" -> {
                return teleported(packet);
            }
            case "ClientboundChunkBatchFinishedPacket" -> send("ServerboundChunkBatchReceivedPacket", 20F);
            case "ClientboundOpenScreenPacket" -> {
                container = (Integer) get(packet, "getContainerId");
                return "OPEN " + container;
            }
            case "ClientboundContainerSetContentPacket" -> {
                if ((Integer) get(packet, "getContainerId") == container) {
                    state = (Integer) get(packet, "getStateId");
                }
                Object items = get(packet, "getItems");
                StringBuilder line = new StringBuilder("CONTENT " + get(packet, "getContainerId"));
                for (int i = 0; i < Array.getLength(items); i++) {
                    Object item = Array.get(items, i);
                    if (item != null) {
                        line.append(' ').append(i).append('=').append(get(item, "getId")).append('*').append(get(item, "getAmount"));
                    }
                }
                return line.toString();
            }
            case "ClientboundContainerSetSlotPacket" -> {
                if ((Integer) get(packet, "getContainerId") == container) {
                    state = (Integer) get(packet, "getStateId");
                }
                return "SLOT " + get(packet, "getContainerId") + " " + get(packet, "getSlot") + " " + String.valueOf(get(packet, "getItem")).replace('\n', '~');
            }
            case "ClientboundContainerSetDataPacket" -> {
                return "DATA " + get(packet, "getValue");
            }
            case "ClientboundDisguisedChatPacket" -> {
                return "COMMANDCHAT " + (get(packet, "getMessage") instanceof net.kyori.adventure.text.TextComponent text ? text.content() : "?");
            }
            case "ClientboundPlayerChatPacket" -> {
                // 1.21.5 and later: the vanilla client leaves when this number is not the next one
                int expected = chats++;
                try {
                    int number = (Integer) get(packet, "getGlobalIndex");
                    if (number != expected) {
                        return "BADCHAT number " + number + " instead of " + expected + ": " + get(packet, "getContent");
                    }
                } catch (NoSuchMethodException old) {
                    // not numbered yet
                }
                return "PLAYERCHAT " + get(packet, "getContent");
            }
            case "ClientboundContainerClosePacket" -> {
                container = 0;
                return "CLOSED";
            }
            case "ClientboundRespawnPacket" -> {
                loaded();
                return "RESPAWN";
            }
            case "ClientboundSetHealthPacket" -> {
                return "HEALTH " + get(packet, "getHealth");
            }
            default -> { }
        }
        return null;
    }

    private String teleported(Object packet) throws Exception {
        Object at;
        try {
            at = get(packet, "getPosition");
        } catch (NoSuchMethodException old) {
            at = packet; // before 1.21.2 the packet itself has the coordinates
        }
        double[] to = {((Number) get(at, "getX")).doubleValue(), ((Number) get(at, "getY")).doubleValue(), ((Number) get(at, "getZ")).doubleValue()};
        if (((java.util.Collection<?>) get(packet, "getRelatives", "getRelative")).stream().anyMatch(r -> r.toString().equals("X"))) {
            for (int i = 0; i < 3; i++) {
                to[i] += position[i];
            }
        }
        position = to;
        int id = (Integer) get(packet, "getId", "getTeleportId");
        if (parameters("ServerboundAcceptTeleportationPacket") == 6) {
            send("ServerboundAcceptTeleportationPacket", id, to[0], to[1], to[2], get(packet, "getYRot", "getYaw"), get(packet, "getXRot", "getPitch"));
        } else {
            send("ServerboundAcceptTeleportationPacket", id);
        }
        loaded();
        endTick();
        return String.format(java.util.Locale.ROOT, "POS %.1f %.1f %.1f", to[0], to[1], to[2]);
    }

    /** 1.21.4 and later ignore a player's actions until the client says its world is loaded. */
    private void loaded() throws Exception {
        Class<?> packet = type("ServerboundPlayerLoadedPacket");
        if (packet == Void.class) {
            return;
        }
        Object instance;
        try {
            instance = packet.getField("INSTANCE").get(null);
        } catch (NoSuchFieldException none) {
            instance = packet.getConstructor().newInstance();
        }
        send.invoke(session, instance);
    }
}
