package org.Cry_Legende.sHSit;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Bed;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Player;
import org.bukkit.entity.Shulker;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityToggleSwimEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Toutes les poses en cours, une par joueur, et toutes les règles anti-abus (start*). Assis : faux véhicule en
 * paquets. Spin : pose de trident en paquets, joueur figé par ses attributs (sans siège, jambes droites). Couché : métadonnées de sommeil en paquets pour les spectateurs, et pour le joueur
 * lui-même une copie couchée qui porte sa caméra. Ramper et bellyflop : vraie nage
 * côté serveur et plafond invisible côté client (shulker invisible en paquets). Sur la tête d'un joueur : vraie monture, pour que les
 * flags WorldGuard « ride » et le parkour la voient.
 */
final class Sessions {

    /** Position entière d'un bloc, sans garder le monde chargé en mémoire. */
    record BlockKey(UUID world, int x, int y, int z) {
        static BlockKey of(Block block) {
            return new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        }

        Block block() {
            World world = Bukkit.getWorld(this.world);
            return world == null ? null : world.getBlockAt(x, y, z);
        }
    }

    static final class Session {
        final Player player;
        final Kind kind;
        /** Où le joueur se tenait debout avant de se poser (gardé quand il passe d'un siège à l'autre). */
        final Location origin;
        /** Où le serveur voit le joueur pendant la pose : il ne doit plus bouger. */
        Location rest;
        Vector center = new Vector();
        BlockKey support;
        BlockData supportData;
        /** Assis par /shsit seat sur un meuble fait d'entités : l'entité qui porte le siège (sa boîte de clic, sa collision). */
        UUID holder;
        /**
         * Assis sur un meuble (/shsit seat) : la place se compte par point et non par bloc (un canapé a deux places dans
         * le même bloc). Pas d'entrée dans byBlock.
         */
        boolean furniture;
        /** Assis, spin, couché : le point de la surface où le joueur est posé. */
        Location seat;
        int vehicleId;
        UUID vehicleUuid;
        Location vehicleAt;
        UUID carrier;
        Location bed;
        BlockData bedReal;
        BlockData bedFake;
        boolean sleepingIgnored;
        /** Couché : copie du joueur vue par lui seul, sa caméra s'y installe une fois la pose active. */
        int cloneId;
        UUID cloneUuid;
        Location cloneAt;
        boolean active;
        /** Couché : spectateurs arrivés depuis le dernier contrôle, servis au contrôle suivant. */
        Set<UUID> arriving = new HashSet<>();
        /** Ramper : plafond invisible (shulker sur un support) envoyé au joueur seul, et où son support a été mis. */
        int ceilingSupportId;
        UUID ceilingSupportUuid;
        int ceilingBoxId;
        UUID ceilingBoxUuid;
        Location ceilingAt;
        final Set<UUID> viewers = ConcurrentHashMap.newKeySet();
        int age;

        Session(Player player, Kind kind) {
            this(player, kind, player.getLocation());
        }

        Session(Player player, Kind kind, Location origin) {
            this.player = player;
            this.kind = kind;
            this.origin = origin;
        }
    }

    /**
     * La pose du joueur (sit, lay, spin, bellyflop, crawl, playersit), ou une chaîne vide s'il n'est pas posé. Lisible
     * depuis n'importe quel thread (placeholder).
     */
    String poseOf(UUID player) {
        Session session = byPlayer.get(player);
        return session == null ? "" : session.kind.id;
    }

    /** Résultat d'une tentative : la clé du message à envoyer, et s'il ne répond qu'à une commande (un clic reste alors silencieux). */
    enum Result {
        OK(null, false), COOLDOWN("cooldown", true), UNAVAILABLE("unavailable", true), BLOCKED("blocked", true),
        FAILED("region", true), DISABLED("disabled", true),
        WORLD("world", false), OCCUPIED("occupied", false), NO_ROOM("no-room", false), ISLAND("island", false),
        REGION("region", false), NOT_ON_GROUND("not-on-ground", false), TARGET("target-refuses", false), STACK("stack-full", false);

        final String message;
        final boolean commandOnly;

        Result(String message, boolean commandOnly) {
            this.message = message;
            this.commandOnly = commandOnly;
        }
    }

    private static final int[][] RING = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    /** Sols cherchés autour du siège pour se relever : de tant de blocs sous sa surface à tant de blocs au-dessus. */
    private static final double STAND_BELOW = 2.0;
    private static final double STAND_ABOVE = 2.0;
    /** Un joueur qui a cliqué en sautant se relève au sol d'où il a sauté, cherché jusqu'à cette profondeur. */
    private static final double JUMP_DROP = 3.0;
    /** Distance maximale entre le siège et un sol trouvé autour de lui. */
    private static final double STAND_REACH = 3.0;
    /** Écart à partir duquel un joueur posé n'est plus là où le serveur le tient : seul un client modifié y arrive. */
    private static final double DRIFT = 0.5;
    /** Hauteur de la tête assise au-dessus de la surface du siège (pieds à 0,6 sous la surface, yeux à 1,62 des pieds). */
    private static final double SEAT_DROP = 0.6;
    /** Décalage de l'entité couchée vers la tête par rapport au centre du corps (voir attemptLay). */
    private static final double HEAD_SHIFT = 0.6;
    /** Hauteur de l'entité couchée au-dessus du sol : celle d'un dormeur au-dessus de son matelas. */
    private static final double LAY_HEIGHT = 0.125;
    /** Inclinaison de la copie couchée : en vue F5, la caméra regarde le joueur d'un peu plus haut. */
    private static final float CLONE_PITCH = 20.0f;
    /**
     * Ramper : hauteur du bas du plafond invisible au-dessus des pieds. Le client rampe quand il tient sur 0,6 de haut mais
     * pas sur 1,5 (accroupi) ; à 1,125, il peut encore monter une dalle ou une marche (0,5) sans se cogner.
     */
    private static final double CEILING_LIFT = 1.125;
    /** Ticks entre l'arrivée de la copie chez le client et sa pose de sommeil (voir Packets#spawnClone). */
    private static final long LAY_DELAY = 3L;

    private final SHSit plugin;
    private final RegionGuard regions;
    private final IslandGuard islands;
    private final NamespacedKey offKey;
    private final NamespacedKey freezeKey;
    private final NamespacedKey standKey;
    private final NamespacedKey gravityKey;
    private final NamespacedKey jumpKey;

    // Concurrentes : la mort d'un joueur appelle end() depuis le thread de son monde, en parallèle des autres mondes
    // (ni clé ni valeur nulle : register() ne pose le bloc que s'il y a un support)
    private final Map<UUID, Session> byPlayer = new ConcurrentHashMap<>();
    private final Map<BlockKey, UUID> byBlock = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastStart = new ConcurrentHashMap<>();
    private final Set<UUID> selfTeleport = ConcurrentHashMap.newKeySet();
    /** Porteurs qui ont déjà lu comment refuser, depuis leur connexion. */
    private final Set<UUID> told = ConcurrentHashMap.newKeySet();
    private CrawlHandler crawlHandler;
    private int crawlers;

    Sessions(SHSit plugin, RegionGuard regions, IslandGuard islands) {
        this.plugin = plugin;
        this.regions = regions;
        this.islands = islands;
        this.offKey = new NamespacedKey(plugin, "playersit_off");
        this.freezeKey = new NamespacedKey(plugin, "bellyflop");
        this.standKey = new NamespacedKey(plugin, "stand");
        this.gravityKey = new NamespacedKey(plugin, "seat_gravity");
        this.jumpKey = new NamespacedKey(plugin, "pose_jump");
    }

    Session of(Player player) {
        return byPlayer.get(player.getUniqueId());
    }

    /** Une pose en cours, pour /shsit list. */
    record Pose(String player, Kind kind, String world) {
    }

    /** Les poses en cours, triées par pseudo. Lecture seule. */
    List<Pose> poses() {
        List<Pose> poses = new ArrayList<>();
        for (Session session : byPlayer.values()) {
            Player player = session.player;
            poses.add(new Pose(player.getName(), session.kind, player.getWorld().getName()));
        }
        poses.sort(Comparator.comparing(Pose::player, String.CASE_INSENSITIVE_ORDER));
        return poses;
    }

    boolean has(Player player) {
        return byPlayer.containsKey(player.getUniqueId());
    }

    // ------------------------------------------------------------------ règles communes

    private Result precheck(Player player, Kind kind, Location guardAt) {
        Settings settings = plugin.settings();
        if (!settings.enabled.contains(kind)) {
            return Result.DISABLED;
        }
        Session current = byPlayer.get(player.getUniqueId());
        if (current != null && drifted(current, player)) {
            end(current, true);
            return Result.UNAVAILABLE;
        }
        Long last = lastStart.get(player.getUniqueId());
        if (last != null && System.currentTimeMillis() - last < settings.cooldownMillis) {
            return Result.COOLDOWN;
        }
        if (!isFree(player)) {
            return Result.UNAVAILABLE;
        }
        World world = guardAt.getWorld();
        if (!settings.worlds.isEmpty() && !settings.worlds.contains(world.getName())) {
            return Result.WORLD;
        }
        if (settings.debug && regions != null) {
            plugin.getLogger().info(player.getName() + " -> région : " + regions.describe(player, guardAt, kind));
        }
        return forbidden(player, kind, guardAt);
    }

    /**
     * Le joueur n'est plus là où sa pose le tient. Le serveur garde un joueur assis dans le bloc de son siège : un client
     * modifié qui bouge quand même en sortirait de l'autre côté du sol. Sa place du moment ne compte alors plus.
     */
    private static boolean drifted(Session session, Player player) {
        if (session.kind == Kind.CRAWL || session.kind == Kind.PLAYERSIT || session.kind == Kind.LAY && !session.active) {
            return false;
        }
        Location here = player.getLocation();
        return here.getWorld() != session.rest.getWorld() || here.distanceSquared(session.rest) > DRIFT * DRIFT;
    }

    /** Ce qui interdit cette pose à cet endroit (région ou île), ou null. */
    private Result forbidden(Player player, Kind kind, Location at) {
        if (player.hasPermission("shsit.bypass")) {
            return null;
        }
        if (regions != null && !regions.allows(player, at, kind)) {
            return Result.REGION;
        }
        return islands != null && !islands.allows(player, at) ? Result.ISLAND : null;
    }

    private boolean isFree(Player player) {
        return !player.isDead() && !player.isSleeping() && !player.isInsideVehicle()
                && player.getPassengers().isEmpty() && !player.isGliding() && !player.isSwimming()
                && !player.isFlying() && !player.isInWater() && player.getGameMode() != GameMode.SPECTATOR;
    }

    private Result logged(Player player, Kind kind, Result result) {
        if (plugin.settings().debug && result != Result.COOLDOWN) {
            plugin.getLogger().info(player.getName() + " -> " + kind.id + " " + result);
        }
        return result;
    }

    /** Refus silencieux d'une règle anti-mur, avec sa raison dans le journal de debug. */
    private Result blocked(Player player, String why) {
        if (plugin.settings().debug) {
            plugin.getLogger().info(player.getName() + " -> refus anti-mur : " + why);
        }
        return Result.BLOCKED;
    }

    // ------------------------------------------------------------------ assis (faux véhicule) et spin

    /**
     * @param support    bloc qui porte le siège (un bloc ne porte qu'un joueur)
     * @param seat       surface où se posent les fesses, au niveau du bloc
     * @param clickPoint point cliqué sur le bloc, ou null pour une commande
     * @param clicked    bloc cliqué quand ce n'est pas le siège (la dalle qui porte un tapis), sinon null
     * @param yaw        orientation à donner au joueur, ou null pour ne pas le tourner
     */
    Result startSeat(Player player, Kind kind, Block support, Location seat, Vector clickPoint, Block clicked, Float yaw) {
        return logged(player, kind, attemptSeat(player, kind, support, seat, clickPoint, clicked, yaw, false));
    }

    /** Meuble : une place est prise si un joueur posé a son siège à moins de 0,4 bloc de ce point. */
    boolean seatTaken(Location seat) {
        for (Session other : byPlayer.values()) {
            Location at = other.seat;
            if (at != null && at.getWorld() != null && at.getWorld().equals(seat.getWorld()) && at.distanceSquared(seat) < 0.16) {
                return true;
            }
        }
        return false;
    }

    private Result attemptSeat(Player player, Kind kind, Block support, Location seat, Vector clickPoint, Block clicked,
                               Float yaw, boolean furniture) {
        Result refused = precheck(player, kind, seat);
        if (refused != null) {
            return refused;
        }
        Settings settings = plugin.settings();
        World world = seat.getWorld();
        BlockKey key = BlockKey.of(support);
        if (furniture ? seatTaken(seat) : byBlock.containsKey(key)) {
            return Result.OCCUPIED;
        }

        // Anti-mur : le clic doit viser le siège sans rien au milieu, et le chemin du corps jusqu'au
        // siège doit être libre, sinon s'asseoir servirait à traverser un mur.
        Location feet = player.getLocation();
        Location eye = player.getEyeLocation();
        if (clickPoint != null) {
            if (eye.distanceSquared(seat) > settings.maxDistance * settings.maxDistance) {
                return blocked(player, "trop loin des yeux");
            }
            if (!Space.visible(world, eye.toVector(), clickPoint, support, clicked)) {
                return blocked(player, "bloc entre les yeux et le point cliqué " + clickPoint);
            }
        }
        if (Math.abs(seat.getY() - feet.getY()) > 2.5) {
            return blocked(player, "siège à " + String.format(java.util.Locale.ROOT, "%.2f", seat.getY() - feet.getY()) + " bloc des pieds");
        }
        if (!Space.visible(world, feet.toVector().add(new Vector(0.0, 0.9, 0.0)),
                seat.toVector().add(new Vector(0.0, 0.3, 0.0)), support)) {
            return blocked(player, "bloc entre le corps (pieds " + String.format(java.util.Locale.ROOT, "%.2f", feet.getY())
                    + ") et le siège");
        }

        boolean spin = kind == Kind.SPIN;
        if (!Space.roomAbove(seat, spin ? 1.62 : 1.62 - SEAT_DROP)) {
            return Result.NO_ROOM;
        }

        Session previous = byPlayer.get(player.getUniqueId());
        Location origin = feet;
        if (previous != null) {
            // D'un siège à l'autre, il ne s'est jamais tenu debout près du premier : il se relèvera là où il se tenait avant de
            // s'asseoir. Sinon, deux sièges vus par une petite ouverture suffiraient pour entrer dans une pièce fermée.
            origin = standPoint(player, previous, false);
            if (origin == null || !usable(world, seat.toVector().add(new Vector(0.0, 0.5, 0.0)), origin, support,
                    settings.maxDistance + 2.0)) {
                return blocked(player, "trop loin ou hors de vue de là où il se tenait avant de s'asseoir");
            }
        }

        leavePrevious(player);
        Session session = new Session(player, kind, origin);
        // Spin : le corps tourne autour des pieds, à plat ; posé au sol il s'y enfoncerait à moitié. Il flotte donc 0,6 bloc
        // au-dessus de la surface (sans gravité pendant la pose), comme quand il était passager du faux siège.
        Location rest = new Location(world, seat.getX(), spin ? seat.getY() + SEAT_DROP : seat.getY() - SEAT_DROP, seat.getZ(),
                yaw != null ? yaw : feet.getYaw(), feet.getPitch());
        if ((rest.distanceSquared(feet) > 0.0004 || yaw != null) && !teleportSelf(player, rest)) {
            // Un autre plugin refuse ce déplacement (région fermée, parcours) : le joueur reste debout où il était
            if (previous != null) {
                place(player, previous);
            }
            return Result.FAILED;
        }
        session.rest = rest;
        session.seat = seat.clone();
        session.center = seat.toVector().add(new Vector(0.0, 0.5, 0.0));
        session.support = key;
        session.supportData = normalized(support.getBlockData());
        session.furniture = furniture;
        if (!spin) {
            session.vehicleId = Packets.newEntityId();
            session.vehicleUuid = UUID.randomUUID();
            session.vehicleAt = new Location(world, seat.getX(), seat.getY(), seat.getZ(), rest.getYaw(), 0.0f);
        }
        register(session);
        hold(player);
        if (spin) {
            // Sans siège : un passager est toujours dessiné jambes pliées. Il tient sur place par ses attributs.
            freeze(player, true);
        }
        syncViewers(session);
        return Result.OK;
    }

    /**
     * Assis par /shsit seat : sur un siège qui n'est pas un bloc de la liste, un meuble fait d'entités (boîte de clic,
     * collision) qu'un autre plugin pose, et qui donne lui-même le point et l'orientation. Mêmes règles qu'un clic sur un
     * escalier ; la commande ne vient que d'un clic sur le meuble, d'où un contrôle des yeux au siège lui-même. Le siège
     * tient tant que l'entité qui le porte existe : meuble cassé, le joueur se relève.
     *
     * @param seat surface où se posent les fesses
     * @param yaw  orientation du siège, ou null : le joueur regarde alors du côté d'où il vient
     */
    Result startCommandSeat(Player player, Location seat, Float yaw) {
        Settings settings = plugin.settings();
        Location eye = player.getEyeLocation();
        Block support = seat.getBlock();
        if (!seat.getWorld().equals(eye.getWorld())) {
            return logged(player, Kind.SIT, Result.WORLD);
        }
        // Le point du siège est dans le meuble, à moins d'un bloc de la boîte qu'on a cliquée
        double reach = settings.maxDistance + 1.0;
        if (eye.distanceSquared(seat) > reach * reach) {
            return logged(player, Kind.SIT, blocked(player, "siège trop loin des yeux"));
        }
        if (!Space.visible(seat.getWorld(), eye.toVector(), seat.toVector(), support)) {
            return logged(player, Kind.SIT, blocked(player, "bloc entre les yeux et le siège"));
        }
        if (yaw == null) {
            Location feet = player.getLocation();
            double dx = feet.getX() - seat.getX();
            double dz = feet.getZ() - seat.getZ();
            yaw = dx * dx + dz * dz < 0.01 ? feet.getYaw() : (float) Math.toDegrees(Math.atan2(-dx, dz));
        }
        Result result = logged(player, Kind.SIT, attemptSeat(player, Kind.SIT, support, seat, null, null, yaw, true));
        Session session = of(player);
        if (result == Result.OK && session != null) {
            session.holder = holder(seat);
        }
        return result;
    }

    /** L'entité d'un meuble sous la surface d'un siège (boîte de clic, collision, support), ou null. */
    private static UUID holder(Location seat) {
        Vector under = seat.toVector().subtract(new Vector(0.0, 0.05, 0.0));
        for (Entity entity : seat.getWorld().getNearbyEntities(seat, 1.5, 1.5, 1.5)) {
            if ((entity instanceof Interaction || entity instanceof Shulker || entity instanceof ArmorStand)
                    && entity.getBoundingBox().expand(0.01).contains(under)) {
                return entity.getUniqueId();
            }
        }
        return null;
    }

    /**
     * Plus de marche (ni de saut si demandé) : le client applique lui-même ces attributs. Transitoires, ils ne sont pas
     * écrits dans les données du joueur si le serveur s'arrête pendant la pose.
     */
    private void freeze(Player player, boolean jump) {
        AttributeInstance speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (speed != null && speed.getModifier(freezeKey) == null) {
            speed.addTransientModifier(new AttributeModifier(freezeKey, -1.0, AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        }
        AttributeInstance strength = jump ? player.getAttribute(Attribute.JUMP_STRENGTH) : null;
        if (strength != null && strength.getModifier(jumpKey) == null) {
            strength.addTransientModifier(new AttributeModifier(jumpKey, -1.0, AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        }
    }

    private void unfreeze(Player player) {
        AttributeInstance speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (speed != null && speed.getModifier(freezeKey) != null) {
            speed.removeModifier(freezeKey);
        }
        AttributeInstance strength = player.getAttribute(Attribute.JUMP_STRENGTH);
        if (strength != null && strength.getModifier(jumpKey) != null) {
            strength.removeModifier(jumpKey);
        }
    }

    /**
     * Le siège n'existe que chez les clients : le serveur croit le joueur debout à sa place et le fait tomber à chaque tick
     * avant de le remettre en place. Au-dessus du vide (banc suspendu), sa pose basculait alors entre couché et accroupi en
     * boucle, chez lui et chez les spectateurs. Sans gravité pendant la pose, il reste où il est. Le modificateur est
     * transitoire : rien n'est écrit dans ses données si le serveur s'arrête pendant la pose.
     */
    private void hold(Player player) {
        AttributeInstance gravity = player.getAttribute(Attribute.GRAVITY);
        if (gravity != null && gravity.getModifier(gravityKey) == null) {
            gravity.addTransientModifier(new AttributeModifier(gravityKey, -1.0, AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        }
    }

    private void release(Player player) {
        AttributeInstance gravity = player.getAttribute(Attribute.GRAVITY);
        if (gravity != null && gravity.getModifier(gravityKey) != null) {
            gravity.removeModifier(gravityKey);
        }
    }

    // ------------------------------------------------------------------ couché

    Result startLay(Player player, Block floor, Location surface) {
        return logged(player, Kind.LAY, attemptLay(player, floor, surface));
    }

    private Result attemptLay(Player player, Block floor, Location surface) {
        Result refused = precheck(player, Kind.LAY, surface);
        if (refused != null) {
            return refused;
        }
        BlockKey key = BlockKey.of(floor);
        if (byBlock.containsKey(key)) {
            return Result.OCCUPIED;
        }
        World world = surface.getWorld();
        Location feet = player.getLocation();
        BlockFace direction = directionOf(feet.getYaw());
        boolean alongZ = direction == BlockFace.NORTH || direction == BlockFace.SOUTH;
        // 0,1 de marge au sol : un chemin de terre est 1/16 plus bas que l'herbe d'à côté, le corps peut y déborder
        BoundingBox body = new BoundingBox(surface.getX() - (alongZ ? 0.3 : 0.9), surface.getY() + 0.1,
                surface.getZ() - (alongZ ? 0.9 : 0.3), surface.getX() + (alongZ ? 0.3 : 0.9), surface.getY() + 0.65,
                surface.getZ() + (alongZ ? 0.9 : 0.3));
        if (Space.collides(world, body)) {
            return Result.NO_ROOM;
        }

        leavePrevious(player);
        Session session = new Session(player, Kind.LAY);
        // Le moteur de rendu vanilla dessine le corps couché de 1,52 bloc côté pieds à 0,36 côté tête de la position de
        // l'entité, 0,125 au-dessus de sa surface comme sur un matelas : pour que le corps soit centré sur la place,
        // l'entité se tient 0,6 bloc côté tête (derrière le regard). Tête droite : pas d'inclinaison.
        Location rest = new Location(world, surface.getX() - direction.getModX() * HEAD_SHIFT, surface.getY() + LAY_HEIGHT,
                surface.getZ() - direction.getModZ() * HEAD_SHIFT, feet.getYaw(), 0.0f);
        session.rest = rest;
        session.seat = surface.clone();
        session.center = surface.toVector().add(new Vector(0.0, 0.5, 0.0));
        session.support = key;
        session.supportData = normalized(floor.getBlockData());
        // Le lit fantôme qui donne son sens à la pose est enterré en bas du monde, hors de vue
        session.bed = new Location(world, surface.getX(), world.getMinHeight(), surface.getZ());
        session.bedReal = session.bed.getBlock().getBlockData();
        Bed bed = (Bed) Material.WHITE_BED.createBlockData();
        bed.setPart(Bed.Part.HEAD);
        bed.setFacing(direction.getOppositeFace());
        session.bedFake = bed;
        // Copie tournée vers sa tête : en vue F5, la caméra se place derrière les pieds et voit le corps en entier
        session.cloneId = Packets.newEntityId();
        session.cloneUuid = UUID.randomUUID();
        session.cloneAt = new Location(world, rest.getX(), rest.getY(), rest.getZ(), feet.getYaw() + 180.0f, CLONE_PITCH);
        session.sleepingIgnored = player.isSleepingIgnored();
        player.setSleepingIgnored(true);
        register(session);
        Packets.spawnClone(player, session.cloneId, session.cloneUuid, session.cloneAt);
        Bukkit.getScheduler().runTaskLater(plugin, () -> activateLay(session), LAY_DELAY);
        return Result.OK;
    }

    /**
     * Couché, quelques ticks après la commande : la copie s'endort et reçoit la caméra du joueur, qui se voit allongé
     * (vue du lit en première personne, son corps en entier en F5). Son client ne dessine plus son vrai joueur et
     * n'envoie plus sa position : le serveur le garde où il est posé, et les spectateurs voient ce vrai joueur couché.
     */
    private void activateLay(Session session) {
        Player player = session.player;
        if (byPlayer.get(player.getUniqueId()) != session || !player.isOnline()) {
            return;
        }
        session.active = true;
        Packets.sleep(player, session.cloneId, session.bed);
        player.sendBlockChange(session.bed, session.bedFake);
        Packets.camera(player, session.cloneId);
        if (!teleportSelf(player, session.rest)) {
            end(session, true);
            return;
        }
        syncViewers(session, true);
        Component hint = plugin.messages().get("lay-hint");
        if (hint != null) {
            player.sendActionBar(hint);
        }
    }

    // ------------------------------------------------------------------ ramper et bellyflop

    Result startCrawl(Player player, Kind kind) {
        return logged(player, kind, attemptCrawl(player, kind));
    }

    private Result attemptCrawl(Player player, Kind kind) {
        Location feet = player.getLocation();
        Result refused = precheck(player, kind, feet);
        if (refused != null) {
            return refused;
        }
        BoundingBox swim = new BoundingBox(feet.getX() - 0.3, feet.getY() + 0.01, feet.getZ() - 0.3, feet.getX() + 0.3,
                feet.getY() + 0.6, feet.getZ() + 0.3);
        if (Space.collides(feet.getWorld(), swim)) {
            return Result.NO_ROOM;
        }
        leavePrevious(player);
        Session session = new Session(player, kind);
        session.rest = feet;
        register(session);
        player.setSwimming(true);
        if (kind == Kind.BELLYFLOP) {
            freeze(player, false);
        }
        crawling(1);
        session.ceilingSupportId = Packets.newEntityId();
        session.ceilingSupportUuid = UUID.randomUUID();
        session.ceilingBoxId = Packets.newEntityId();
        session.ceilingBoxUuid = UUID.randomUUID();
        session.ceilingAt = ceilingFor(feet);
        Packets.spawnCeiling(player, session.ceilingSupportId, session.ceilingSupportUuid, session.ceilingBoxId,
                session.ceilingBoxUuid, session.ceilingAt);
        return Result.OK;
    }

    /** Où mettre le plafond invisible pour ces pieds (voir {@link #CEILING_LIFT}). */
    private static Location ceilingFor(Location feet) {
        return new Location(feet.getWorld(), feet.getX(), feet.getY() + CEILING_LIFT, feet.getZ());
    }

    /**
     * Le client se baisse tout seul sous un plafond : son plafond invisible le suit. Une dalle ou un bloc fantôme
     * au-dessus de la tête se voyait en F5 ; le shulker invisible, lui, ne se dessine jamais.
     */
    private void updateCeiling(Session session) {
        Location want = ceilingFor(session.player.getLocation());
        if (session.ceilingAt != null && session.ceilingAt.getWorld() == want.getWorld()
                && session.ceilingAt.distanceSquared(want) < 1.0E-4) {
            return;
        }
        session.ceilingAt = want;
        Packets.teleport(session.player, session.ceilingSupportId, want);
    }

    /** Un joueur de plus ou de moins qui rampe : les écouteurs arrivent avec le premier et partent avec le dernier. */
    private synchronized void crawling(int change) {
        crawlers = Math.max(0, crawlers + change);
        if (crawlers > 0 && crawlHandler == null) {
            crawlHandler = new CrawlHandler();
            Bukkit.getPluginManager().registerEvents(crawlHandler, plugin);
        } else if (crawlers == 0 && crawlHandler != null) {
            HandlerList.unregisterAll(crawlHandler);
            crawlHandler = null;
        }
    }

    /** Écouteurs du ramper, enregistrés seulement tant que quelqu'un rampe. */
    final class CrawlHandler implements Listener {
        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onMove(PlayerMoveEvent event) {
            Session session = byPlayer.get(event.getPlayer().getUniqueId());
            if (session != null && session.kind.isCrawl() && event.hasChangedPosition()) {
                updateCeiling(session);
            }
        }

        @EventHandler(priority = EventPriority.LOWEST)
        public void onSwim(EntityToggleSwimEvent event) {
            if (event.getEntity() instanceof Player player) {
                Session session = byPlayer.get(player.getUniqueId());
                if (session != null && session.kind.isCrawl()) {
                    event.setCancelled(true);
                }
            }
        }
    }

    // ------------------------------------------------------------------ sur la tête d'un joueur

    /** Inverse le réglage « on peut s'asseoir sur moi » et renvoie le nouveau (vrai = autorisé). */
    boolean togglePlayerSit(Player player) {
        boolean allowed = player.getPersistentDataContainer().has(offKey, PersistentDataType.BYTE);
        if (allowed) {
            player.getPersistentDataContainer().remove(offKey);
        } else {
            player.getPersistentDataContainer().set(offKey, PersistentDataType.BYTE, (byte) 1);
        }
        return allowed;
    }

    Result startPlayerSit(Player rider, Player target) {
        return logged(rider, Kind.PLAYERSIT, attemptPlayerSit(rider, target));
    }

    private Result attemptPlayerSit(Player rider, Player target) {
        Settings settings = plugin.settings();
        if (target.equals(rider) || target.getWorld() != rider.getWorld()) {
            return Result.UNAVAILABLE;
        }
        Result refused = precheck(rider, Kind.PLAYERSIT, target.getLocation());
        if (refused != null) {
            return refused;
        }
        if (target.getPersistentDataContainer().has(offKey, PersistentDataType.BYTE)) {
            return Result.TARGET;
        }
        Session targetSession = of(target);
        if (targetSession != null && targetSession.kind != Kind.PLAYERSIT) {
            return Result.UNAVAILABLE;
        }
        if (rider.getLocation().distanceSquared(target.getLocation()) > settings.maxDistance * settings.maxDistance
                || !Space.visible(rider.getWorld(), rider.getEyeLocation().toVector(),
                target.getEyeLocation().toVector(), null)) {
            return Result.BLOCKED;
        }
        Entity top = target;
        int riders = 0;
        while (!top.getPassengers().isEmpty()) {
            Entity next = top.getPassengers().get(0);
            if (!(next instanceof Player)) {
                return Result.UNAVAILABLE;
            }
            top = next;
            riders++;
        }
        if (riders >= settings.maxStack) {
            return Result.STACK;
        }
        leavePrevious(rider);
        Session session = new Session(rider, Kind.PLAYERSIT);
        session.carrier = target.getUniqueId();
        session.rest = rider.getLocation();
        if (!top.addPassenger(rider)) {
            return Result.FAILED;
        }
        register(session);
        tellCarrier(target, rider);
        return Result.OK;
    }

    /**
     * Le porteur lit qui vient de monter sur sa tête et comment faire descendre. Sur une pile, c'est celui du bas, chez
     * qui toute la pile est posée.
     */
    private void tellCarrier(Player target, Player rider) {
        Entity bottom = target;
        while (bottom.getVehicle() instanceof Player below) {
            bottom = below;
        }
        if (bottom instanceof Player below && !below.canSee(rider)) {
            return;
        }
        Component message = plugin.messages().get(plugin.settings().ejectOnSneak ? "carried" : "carried-no-eject",
                "player", rider.getName());
        if (message != null) {
            bottom.sendActionBar(message);
        }
        // une fois par connexion : comment ne plus porter personne
        Component refuse = plugin.messages().get("carried-refuse");
        if (refuse != null && bottom instanceof Player carrier && told.add(carrier.getUniqueId())) {
            carrier.sendMessage(refuse);
        }
    }

    // ------------------------------------------------------------------ fin de pose

    /**
     * Déjà posé ailleurs (assis qui clique une autre place) : l'ancienne pose se termine avant la nouvelle, sinon sa place
     * restait prise et son faux siège restait affiché chez les autres jusqu'au redémarrage.
     */
    private void leavePrevious(Player player) {
        Session previous = byPlayer.get(player.getUniqueId());
        if (previous != null) {
            end(previous, false);
        }
    }

    void end(Player player, boolean relocate) {
        Session session = byPlayer.get(player.getUniqueId());
        if (session != null) {
            end(session, relocate);
        }
    }

    private void end(Session session, boolean relocate) {
        // Retirée d'abord : deux fils qui finissent la même pose en même temps ne la finissent qu'une fois
        if (!unregister(session)) {
            return;
        }
        if (plugin.settings().debug) {
            StackTraceElement[] trace = new Throwable().getStackTrace();
            plugin.getLogger().info(session.player.getName() + " -> fin de " + session.kind.id + " (replacé : " + relocate
                    + ") par " + trace[1].getMethodName() + " <- " + (trace.length > 2 ? trace[2].getMethodName() : "?"));
        }
        Player player = session.player;
        switch (session.kind) {
            case SIT, SPIN, LAY -> {
                release(player);
                unfreeze(player);
                for (UUID id : session.viewers) {
                    Player viewer = Bukkit.getPlayer(id);
                    if (viewer != null) {
                        stopFor(session, viewer);
                    }
                }
                if (session.kind == Kind.LAY) {
                    // La caméra revient au joueur avant que la copie disparaisse (une caméra sur une entité retirée resterait figée)
                    Packets.camera(player, player.getEntityId());
                    Packets.removeClone(player, session.cloneId, session.cloneUuid);
                    showBed(player, session, session.bedReal);
                    player.setSleepingIgnored(session.sleepingIgnored);
                }
            }
            case CRAWL, BELLYFLOP -> {
                player.setSwimming(false);
                unfreeze(player);
                if (session.ceilingAt != null) {
                    Packets.destroy(player, session.ceilingBoxId, session.ceilingSupportId);
                }
                crawling(-1);
            }
            case PLAYERSIT -> player.leaveVehicle();
        }
        if (relocate && player.isOnline() && !player.isDead()) {
            place(player, session);
        }
    }

    /** Une téléportation venue d'ailleurs : la pose s'arrête avant, le joueur n'est pas ramené. */
    void teleported(Player player, Location from, Location to) {
        if (selfTeleport.contains(player.getUniqueId())) {
            return;
        }
        Session session = of(player);
        if (session != null && (from.getWorld() != to.getWorld() || from.distanceSquared(to) > 0.01)) {
            end(session, false);
        }
    }

    /** Le joueur vient de quitter sa monture (accroupi, mort du porteur...). */
    void dismounted(Player rider) {
        Session session = of(rider);
        if (session != null && session.kind == Kind.PLAYERSIT) {
            boolean moved = selfTeleport.contains(rider.getUniqueId());
            end(session, !moved);
        }
    }

    void supportBroken(Block block) {
        UUID id = byBlock.get(BlockKey.of(block));
        Player player = id == null ? null : Bukkit.getPlayer(id);
        if (player != null) {
            end(player, true);
        }
    }

    /** Fait descendre toute personne assise sur ce joueur. */
    void ejectRiders(Player carrier) {
        for (Entity passenger : new ArrayList<>(carrier.getPassengers())) {
            if (passenger instanceof Player rider) {
                Session session = of(rider);
                if (session != null && session.kind == Kind.PLAYERSIT) {
                    end(session, true);
                }
            }
        }
    }

    void forget(Player player) {
        told.remove(player.getUniqueId());
        lastStart.remove(player.getUniqueId());
        selfTeleport.remove(player.getUniqueId());
    }

    void releaseAll() {
        for (Session session : new ArrayList<>(byPlayer.values())) {
            end(session, session.player.isOnline());
        }
    }

    void startJanitor() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::check, 5L, 5L);
    }

    /** Contrôle régulier : joueur parti, bloc modifié, joueur qui bouge, zone interdite, spectateurs qui arrivent. */
    private void check() {
        for (Session session : new ArrayList<>(byPlayer.values())) {
            Player player = session.player;
            if (!player.isOnline() || player.isDead() || player.getGameMode() == GameMode.SPECTATOR
                    || !player.getWorld().getUID().equals(session.origin.getWorld().getUID())) {
                end(session, false);
                continue;
            }
            session.age += 5;
            if (session.kind == Kind.LAY && !session.active) {
                continue;
            }
            switch (session.kind) {
                case SIT, SPIN, LAY -> {
                    // Un joueur posé ne bouge plus : une petite dérive est recalée, un vrai déplacement met fin à la pose.
                    double drift = player.getLocation().distanceSquared(session.rest);
                    if (drift > 2.25) {
                        end(session, true);
                        continue;
                    }
                    if (drift > 0.0025 && !teleportSelf(player, session.rest)) {
                        end(session, true);
                        continue;
                    }
                    Block block = session.support.block();
                    if (block == null || !normalized(block.getBlockData()).equals(session.supportData)) {
                        end(session, true);
                        continue;
                    }
                    if (session.holder != null) {
                        Entity holder = Bukkit.getEntity(session.holder);
                        if (holder == null || !holder.isValid()) {
                            end(session, true);
                            continue;
                        }
                    }
                    syncViewers(session);
                    if (session.age % 20 == 0) {
                        refresh(session);
                    }
                    if (session.kind == Kind.LAY && session.age % 100 == 0) {
                        player.setStatistic(Statistic.TIME_SINCE_REST, 0);
                    }
                }
                case CRAWL, BELLYFLOP -> {
                    Result why = session.age % 10 == 0 ? forbidden(player, session.kind, player.getLocation()) : null;
                    if (player.isInWater() || player.isFlying() || player.isGliding()) {
                        end(session, false);
                    } else if (why != null) {
                        endForbidden(session, why, false);
                    } else if (drifted(session, player)) {
                        // couché sur le ventre, on ne marche plus : un client qui avance quand même est ramené
                        if (teleportSelf(player, session.rest)) {
                            updateCeiling(session);
                        } else {
                            end(session, false);
                        }
                    }
                }
                case PLAYERSIT -> {
                    Player carrier = Bukkit.getPlayer(session.carrier);
                    Result why = session.age % 10 == 0 ? forbidden(player, Kind.PLAYERSIT, player.getLocation()) : null;
                    if (carrier == null || carrier.isDead() || carrier.getGameMode() == GameMode.SPECTATOR
                            || !player.isInsideVehicle()) {
                        end(session, true);
                    } else if (why != null) {
                        endForbidden(session, why, true);
                    }
                }
            }
        }
    }

    /** Arrivé en rampant ou porté là où sa pose est interdite : elle s'arrête, et le joueur lit pourquoi. */
    private void endForbidden(Session session, Result why, boolean relocate) {
        end(session, relocate);
        Component message = plugin.messages().get(why.message);
        if (message != null) {
            session.player.sendMessage(message);
        }
    }

    // ------------------------------------------------------------------ spectateurs

    private void syncViewers(Session session) {
        syncViewers(session, false);
    }

    /**
     * @param immediate couché : servir tout de suite les spectateurs présents (au début de la pose, ils voient déjà
     *                  le joueur depuis longtemps)
     */
    private void syncViewers(Session session, boolean immediate) {
        Player player = session.player;
        Set<UUID> now = new HashSet<>();
        now.add(player.getUniqueId());
        for (Player viewer : player.getTrackedBy()) {
            if (viewer.canSee(player)) {
                now.add(viewer.getUniqueId());
            }
        }
        for (UUID id : new ArrayList<>(session.viewers)) {
            if (!now.contains(id)) {
                session.viewers.remove(id);
                Player viewer = Bukkit.getPlayer(id);
                if (viewer != null) {
                    stopFor(session, viewer);
                }
            }
        }
        // Couché : un spectateur qui vient de recevoir le joueur attend un contrôle. Au premier tick d'une entité qui
        // dort, le client vanilla la pose sur son lit : celui-ci est au fond du monde.
        Set<UUID> waited = session.arriving;
        session.arriving = new HashSet<>();
        for (UUID id : now) {
            if (session.viewers.contains(id)) {
                continue;
            }
            if (session.kind == Kind.LAY && !immediate && !waited.contains(id)) {
                session.arriving.add(id);
                continue;
            }
            Player viewer = Bukkit.getPlayer(id);
            if (viewer != null) {
                session.viewers.add(id);
                startFor(session, viewer);
            }
        }
    }

    /**
     * Un spectateur perd le joueur posé de vue, parfois pour le revoir au tick d'après (skin changé, joueur caché puis montré) :
     * son client oublie la pose avec le joueur, elle lui sera renvoyée au prochain contrôle.
     */
    void lostSight(Player posed, Player viewer) {
        Session session = byPlayer.get(posed.getUniqueId());
        if (session != null && session.viewers.remove(viewer.getUniqueId())) {
            stopFor(session, viewer);
        }
    }

    private void startFor(Session session, Player viewer) {
        Player player = session.player;
        switch (session.kind) {
            case SIT -> {
                Packets.spawnSeat(viewer, session.vehicleId, session.vehicleUuid, session.vehicleAt);
                Packets.mount(viewer, session.vehicleId, player.getEntityId());
            }
            case SPIN -> Packets.spin(viewer, player);
            case LAY -> {
                // Jamais au joueur couché (il a sa copie) : son client irait se poser sur le lit, au fond du monde, et
                // s'assombrirait. La pose avant le lit : l'entité ne saute pas sur un lit qu'elle ne connaît pas encore.
                if (!viewer.getUniqueId().equals(player.getUniqueId())) {
                    Packets.sleep(viewer, player.getEntityId(), session.bed);
                    viewer.sendBlockChange(session.bed, session.bedFake);
                }
            }
            default -> {
            }
        }
    }

    private void stopFor(Session session, Player viewer) {
        Player player = session.player;
        switch (session.kind) {
            case SIT -> {
                Packets.mount(viewer, session.vehicleId);
                Packets.destroy(viewer, session.vehicleId);
            }
            case SPIN -> Packets.restore(viewer, player);
            case LAY -> {
                if (!viewer.getUniqueId().equals(player.getUniqueId())) {
                    showBed(viewer, session, session.bedReal);
                    Packets.restore(viewer, player);
                }
            }
            default -> {
            }
        }
    }

    /** Le bloc du lit fantôme, pour qui est encore dans son monde : ailleurs, il changerait un bloc du nouveau monde. */
    private static void showBed(Player viewer, Session session, BlockData data) {
        if (viewer.getWorld().equals(session.bed.getWorld())) {
            viewer.sendBlockChange(session.bed, data);
        }
    }

    /**
     * Le serveur renvoie parfois les métadonnées du joueur en entier : on remet la pose par-dessus. Couché, l'entité
     * est aussi remise à sa place, au cas où un client l'aurait posée sur le lit du fond du monde, et la copie reprend
     * l'équipement du joueur.
     */
    private void refresh(Session session) {
        Player player = session.player;
        for (UUID id : session.viewers) {
            Player viewer = Bukkit.getPlayer(id);
            if (viewer == null) {
                continue;
            }
            if (session.kind == Kind.SPIN) {
                Packets.spin(viewer, player);
            } else if (session.kind == Kind.LAY && id.equals(player.getUniqueId())) {
                Packets.teleport(viewer, session.cloneId, session.cloneAt);
                Packets.cloneEquipment(viewer, session.cloneId);
            } else if (session.kind == Kind.LAY) {
                // la pose seule : renvoyer la position de sommeil ferait sauter l'entité au fond du monde
                Packets.layPose(viewer, player.getEntityId());
                Packets.teleport(viewer, player.getEntityId(), player.getLocation());
            }
        }
    }

    // ------------------------------------------------------------------ registre et replacement

    private void register(Session session) {
        byPlayer.put(session.player.getUniqueId(), session);
        if (session.support != null && !session.furniture) {
            byBlock.put(session.support, session.player.getUniqueId());
        }
        lastStart.put(session.player.getUniqueId(), System.currentTimeMillis());
        remember(session);
    }

    /** Faux si cette pose était déjà finie. */
    private boolean unregister(Session session) {
        UUID id = session.player.getUniqueId();
        if (!byPlayer.remove(id, session)) {
            return false;
        }
        session.player.getPersistentDataContainer().remove(standKey);
        if (session.support != null && !session.furniture) {
            byBlock.remove(session.support, id);
        }
        return true;
    }

    /** Faux si un autre plugin a refusé la téléportation (région fermée, parcours) : le joueur n'a alors pas bougé. */
    private boolean teleportSelf(Player player, Location to) {
        UUID id = player.getUniqueId();
        selfTeleport.add(id);
        try {
            return player.teleport(to, PlayerTeleportEvent.TeleportCause.PLUGIN);
        } finally {
            selfTeleport.remove(id);
        }
    }

    /** L'eau qui coule sur une dalle ne doit pas relever le joueur : on ignore waterlogged. */
    private static BlockData normalized(BlockData data) {
        BlockData copy = data.clone();
        if (copy instanceof Waterlogged waterlogged) {
            waterlogged.setWaterlogged(false);
        }
        return copy;
    }

    private static BlockFace directionOf(float yaw) {
        float y = ((yaw + 180.0f) % 360.0f + 360.0f) % 360.0f - 180.0f;
        if (y >= 135.0f || y < -135.0f) {
            return BlockFace.NORTH;
        }
        if (y < -45.0f) {
            return BlockFace.EAST;
        }
        return y < 45.0f ? BlockFace.SOUTH : BlockFace.WEST;
    }

    /**
     * Replace le joueur après la pose. Le point où il se trouve est gardé s'il est libre ; sinon on
     * cherche un sol libre, visible depuis le siège (jamais de l'autre côté d'un mur), en commençant
     * par l'endroit où il se tenait avant de s'asseoir.
     */
    private void place(Player player, Session session) {
        if (session.kind.isCrawl() || !player.isOnline() || player.isDead()) {
            return;
        }
        Location target = standPoint(player, session, true);
        if (target != null) {
            teleportSelf(player, target);
        }
    }

    /**
     * @param keepCurrent vrai pour garder la place actuelle du joueur si elle convient (null est alors renvoyé)
     * @return où relever le joueur, ou null s'il peut rester où il est (ou si rien ne convient)
     */
    private Location standPoint(Player player, Session session, boolean keepCurrent) {
        World world = player.getWorld();
        Location here = player.getLocation();
        Location origin = session.origin;
        Vector center = session.center;
        if (session.kind == Kind.PLAYERSIT) {
            Player carrier = session.carrier == null ? null : Bukkit.getPlayer(session.carrier);
            origin = carrier != null ? carrier.getLocation() : here;
            center = origin.toVector().add(new Vector(0.0, 0.5, 0.0));
        }
        if (!world.getUID().equals(origin.getWorld().getUID())) {
            return null;
        }
        // Le siège ne cache pas le sol à celui qui s'y trouve : son bloc ne compte pas comme un mur
        Block seatBlock = session.support == null ? null : session.support.block();
        if (keepCurrent && !drifted(session, player) && usable(world, center, here, seatBlock, STAND_REACH)) {
            return null;
        }
        // Son point de départ peut être aussi loin que porte un clic : il s'y tenait un instant plus tôt
        double reach = plugin.settings().maxDistance + 2.0;
        if (usable(world, center, origin, seatBlock, reach)) {
            return origin;
        }
        // Parti d'un saut (ou sol disparu depuis) : le sol sous son point de départ
        double ground = Space.floorNear(world, origin.getX(), origin.getY(), origin.getZ(), 0.0, JUMP_DROP);
        if (!Double.isNaN(ground)) {
            Location landed = origin.clone();
            landed.setY(ground);
            if (usable(world, center, landed, seatBlock, reach)) {
                return landed;
            }
        }
        // Les sols réels autour du siège (tapis, dalle, escalier, bloc plein), le plus proche du point de départ d'abord
        List<Location> candidates = new ArrayList<>();
        int baseX = (int) Math.floor(center.getX());
        int baseZ = (int) Math.floor(center.getZ());
        double surface = center.getY() - 0.5;
        for (int[] offset : RING) {
            for (double top : Space.tops(world, baseX + offset[0], baseZ + offset[1], surface - STAND_BELOW,
                    surface + STAND_ABOVE)) {
                Location candidate = new Location(world, baseX + offset[0] + 0.5, top, baseZ + offset[1] + 0.5,
                        here.getYaw(), here.getPitch());
                if (usable(world, center, candidate, seatBlock, STAND_REACH)) {
                    candidates.add(candidate);
                }
            }
        }
        Location reference = origin;
        candidates.sort(Comparator.comparingDouble(candidate -> candidate.distanceSquared(reference)));
        if (!candidates.isEmpty()) {
            return candidates.get(0);
        }
        // Rien de libre autour : debout sur le siège même (ou sur ce qui reste dessous), quitte à se baisser sous un
        // plafond. Rester où le serveur tenait le joueur assis le ferait tomber à travers le bloc.
        if (session.seat != null) {
            double top = Space.floorNear(world, session.seat.getX(), session.seat.getY(), session.seat.getZ(), 0.55, 1.0);
            if (!Double.isNaN(top)) {
                return new Location(world, session.seat.getX(), top, session.seat.getZ(), here.getYaw(), here.getPitch());
            }
        }
        return null;
    }

    private boolean usable(World world, Vector center, Location feet, Block seatBlock, double reach) {
        return feet.distanceSquared(center.toLocation(world)) <= reach * reach && Space.standable(feet)
                && Space.visible(world, center, feet.toVector().add(new Vector(0.0, 0.9, 0.0)), seatBlock);
    }

    // ------------------------------------------------------------------ secours après un arrêt brutal

    /**
     * Assis, le serveur tient le joueur dans le bloc du siège : sauvegardé là par un arrêt brutal, il traverserait le
     * sol à son retour. Le point où le relever est donc noté sur lui, et effacé dès que la pose se termine normalement.
     */
    private void remember(Session session) {
        if (session.seat == null) {
            return;
        }
        Location safe = standPoint(session.player, session, false);
        if (safe != null) {
            session.player.getPersistentDataContainer().set(standKey, PersistentDataType.STRING,
                    safe.getWorld().getUID() + ";" + safe.getX() + ";" + safe.getY() + ";" + safe.getZ());
        }
    }

    /** À la connexion : un joueur qui porte encore la note d'une pose (arrêt brutal du serveur) est relevé. */
    void recover(Player player) {
        // Avant 1.3.3, le gel du bellyflop était enregistré avec le joueur : un arrêt brutal pendant la pose le laissait figé
        unfreeze(player);
        String note = player.getPersistentDataContainer().get(standKey, PersistentDataType.STRING);
        if (note == null) {
            return;
        }
        player.getPersistentDataContainer().remove(standKey);
        try {
            String[] parts = note.split(";");
            World world = Bukkit.getWorld(UUID.fromString(parts[0]));
            Location here = player.getLocation();
            if (world == null || !world.equals(here.getWorld()) || Space.standable(here)) {
                return;
            }
            Location safe = new Location(world, Double.parseDouble(parts[1]), Double.parseDouble(parts[2]),
                    Double.parseDouble(parts[3]), here.getYaw(), here.getPitch());
            if (safe.distanceSquared(here) <= 49.0) {
                if (plugin.settings().debug) {
                    plugin.getLogger().info(player.getName() + " -> relevé à la connexion (arrêt du serveur pendant sa pose), il était à y="
                            + String.format(java.util.Locale.ROOT, "%.3f", here.getY()));
                }
                teleportSelf(player, safe);
            }
        } catch (RuntimeException ignored) {
            // note illisible : rien à faire
        }
    }
}
