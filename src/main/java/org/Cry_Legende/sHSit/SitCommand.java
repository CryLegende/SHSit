package org.Cry_Legende.sHSit;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.util.StringUtil;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** /sit /lay /spin /bellyflop /crawl (chacun s'arrête en le retapant) et /shsit (reload, list, stand, seat). */
final class SitCommand implements CommandExecutor, TabCompleter {

    private static final List<String> ADMIN = List.of("reload", "list", "stand", "seat");

    private final SHSit plugin;
    private final Sessions sessions;
    private final SitListener listener;
    /** Orientations illisibles déjà signalées dans la console (une ligne par texte, pas une par clic). */
    private final Set<String> unreadable = ConcurrentHashMap.newKeySet();

    SitCommand(SHSit plugin, Sessions sessions, SitListener listener) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.listener = listener;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label,
                             @NotNull String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("shsit")) {
            return admin(sender, args);
        }
        Kind kind = Kind.byId(name);
        if (kind == null) {
            return false;
        }
        if (!(sender instanceof Player player)) {
            send(sender, "players-only");
            return true;
        }
        if (kind == Kind.SIT && args.length == 1 && args[0].equalsIgnoreCase("playertoggle")) {
            send(player, sessions.togglePlayerSit(player) ? "playertoggle-on" : "playertoggle-off");
            return true;
        }
        if (!player.hasPermission("shsit.use." + kind.id)) {
            send(player, "no-permission");
            return true;
        }
        Sessions.Session current = sessions.of(player);
        if (current != null) {
            sessions.end(player, true);
            if (current.kind == kind) {
                return true;
            }
        }

        // La pose se fait là où l'on se tient : le sol doit être juste sous les pieds.
        Location feet = player.getLocation();
        Block floor = feet.getWorld().getBlockAt(feet.getBlockX(), (int) Math.floor(feet.getY() - 0.05), feet.getBlockZ());
        double top = Space.surfaceAt(floor, feet.getY());
        if (Double.isNaN(top)) {
            send(player, "not-on-ground");
            return true;
        }
        Location seat = new Location(feet.getWorld(), feet.getX(), floor.getY() + top, feet.getZ(), feet.getYaw(), feet.getPitch());
        Sessions.Result result = switch (kind) {
            case SIT, SPIN -> sessions.startSeat(player, kind, floor, seat, null, null, null);
            case LAY -> sessions.startLay(player, floor, seat);
            default -> sessions.startCrawl(player, kind);
        };
        listener.warn(player, result, true);
        return true;
    }

    private boolean admin(CommandSender sender, String[] args) {
        List<String> allowed = allowed(sender);
        if (allowed.isEmpty()) {
            send(sender, "no-permission-admin");
            return true;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (!allowed.contains(sub)) {
            send(sender, "usage-admin", "commands", String.join("|", allowed));
            return true;
        }
        switch (sub) {
            case "reload" -> reload(sender);
            case "list" -> list(sender);
            case "seat" -> seat(sender, args);
            default -> stand(sender, args);
        }
        return true;
    }

    /**
     * /shsit seat &lt;joueur&gt; &lt;x&gt; &lt;y&gt; &lt;z&gt; [orientation] [hauteur] [avancée] [places] : assoit le joueur en ce
     * point, comme un clic sur un siège. Fait pour les meubles d'autres plugins (la commande de clic d'un bloc
     * BlockDisplayCreator) : x y z est un point du meuble, l'orientation celle du meuble (« ~ » = aucune, le joueur regarde
     * alors du côté d'où il vient), la hauteur et l'avancée placent le siège au-dessus de ce point et vers l'avant du
     * meuble. Places (meuble à plusieurs places, un canapé) : leurs décalages sur le côté, en blocs, séparés par des
     * virgules (« -0.38,0.38 », positif = à droite d'un joueur assis) ; le joueur prend la place libre la plus proche.
     */
    private void seat(CommandSender sender, String[] args) {
        if (args.length < 5 || args.length > 9) {
            send(sender, "usage-seat");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            send(sender, "player-not-found", "player", args[1]);
            return;
        }
        double x;
        double y;
        double z;
        double up;
        double forward;
        double[] sides = {0.0};
        try {
            x = number(args[2]);
            y = number(args[3]);
            z = number(args[4]);
            up = args.length > 6 ? number(args[6]) : 0.0;
            forward = args.length > 7 ? number(args[7]) : 0.0;
            if (args.length > 8) {
                String[] parts = args[8].split(",");
                sides = new double[parts.length];
                for (int i = 0; i < parts.length; i++) {
                    sides[i] = number(parts[i].trim());
                }
            }
        } catch (NumberFormatException e) {
            send(sender, "usage-seat");
            return;
        }
        Float yaw = args.length > 5 ? yaw(args[5]) : null;
        // Mêmes règles qu'un clic sur un escalier : accroupi, on ne s'assoit pas ; déjà posé, le clic ne change rien
        if (target.isSneaking() || !target.hasPermission("shsit.sit") || sessions.has(target)) {
            if (plugin.settings().debug) {
                plugin.getLogger().info(target.getName() + " -> seat ignoré (accroupi " + target.isSneaking()
                        + ", permission shsit.sit " + target.hasPermission("shsit.sit") + ", déjà posé " + sessions.has(target) + ")");
            }
            return;
        }
        Location seat = new Location(target.getWorld(), x, y + up, z);
        if (forward != 0.0 && yaw != null) {
            double radians = Math.toRadians(yaw);
            seat.add(-Math.sin(radians) * forward, 0.0, Math.cos(radians) * forward);
        }
        // Plusieurs places (sans orientation, on ne sait pas où est le côté : une seule place, au point donné) : la plus
        // proche du joueur d'abord, puis les autres si elle est prise
        List<Location> places = new ArrayList<>();
        if (yaw == null || sides.length == 1 && sides[0] == 0.0) {
            places.add(seat);
        } else {
            double radians = Math.toRadians(yaw);
            for (double side : sides) {
                places.add(seat.clone().add(-Math.cos(radians) * side, 0.0, -Math.sin(radians) * side));
            }
            Location feet = target.getLocation();
            places.sort(Comparator.comparingDouble(place -> place.distanceSquared(feet)));
        }
        Sessions.Result result = null;
        for (Location place : places) {
            if (places.size() > 1 && sessions.seatTaken(place)) {
                result = Sessions.Result.OCCUPIED;
                continue;
            }
            result = sessions.startCommandSeat(target, place, yaw);
            if (result != Sessions.Result.OCCUPIED) {
                break;
            }
        }
        listener.warn(target, result, false);
    }

    private static double number(String text) {
        double value = Double.parseDouble(text);
        if (!Double.isFinite(value)) {
            throw new NumberFormatException(text);
        }
        return value;
    }

    /** Orientation en degrés ; « ~ » ou un texte illisible (placeholder non remplacé) = aucune. */
    private Float yaw(String text) {
        if (text.equals("~")) {
            return null;
        }
        try {
            float value = Float.parseFloat(text);
            if (Float.isFinite(value)) {
                return value;
            }
        } catch (NumberFormatException ignored) {
            // signalé ci-dessous
        }
        if (unreadable.add(text)) {
            plugin.getLogger().warning("/shsit seat : orientation « " + text + " » illisible, le joueur regarde du côté d'où il vient.");
        }
        return null;
    }

    private void reload(CommandSender sender) {
        try {
            plugin.reload();
            send(sender, "reloaded");
        } catch (SHSit.ReloadException e) {
            plugin.getLogger().warning(e.file + " illisible, l'ancienne configuration reste active : " + e.getMessage());
            send(sender, "reload-failed", "file", e.file, "error", e.getMessage());
        }
    }

    private void list(CommandSender sender) {
        List<Sessions.Pose> poses = sessions.poses();
        if (poses.isEmpty()) {
            send(sender, "list-empty");
            return;
        }
        send(sender, "list-header", "count", String.valueOf(poses.size()));
        for (Sessions.Pose pose : poses) {
            send(sender, "list-line", "player", pose.player(), "pose", pose.kind().id, "world", pose.world());
        }
    }

    private void stand(CommandSender sender, String[] args) {
        if (args.length < 2) {
            send(sender, "usage-admin", "commands", String.join("|", allowed(sender)));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            send(sender, "player-not-found", "player", args[1]);
            return;
        }
        if (sessions.of(target) == null) {
            send(sender, "stand-none", "player", target.getName());
            return;
        }
        // Les poses se terminent depuis le thread principal, comme à la mort ou aux dégâts
        Bukkit.getScheduler().runTask(plugin, () -> sessions.end(target, true));
        send(sender, "stand-done", "player", target.getName());
    }

    /** Sous-commandes de /shsit que l'expéditeur peut utiliser. */
    private static List<String> allowed(CommandSender sender) {
        List<String> allowed = new ArrayList<>();
        for (String sub : ADMIN) {
            if (sender.hasPermission("shsit.admin." + sub)) {
                allowed.add(sub);
            }
        }
        return allowed;
    }

    private void send(CommandSender sender, String key, String... pairs) {
        Component message = plugin.messages().get(key, pairs);
        if (message != null) {
            sender.sendMessage(message);
        }
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias,
                                      @NotNull String[] args) {
        List<String> completions = new ArrayList<>();
        if (command.getName().equalsIgnoreCase("shsit")) {
            if (args.length == 1) {
                StringUtil.copyPartialMatches(args[0], allowed(sender), completions);
            } else if (args.length == 2 && args[0].equalsIgnoreCase("stand") && sender.hasPermission("shsit.admin.stand")) {
                List<String> names = new ArrayList<>();
                for (Sessions.Pose pose : sessions.poses()) {
                    names.add(pose.player());
                }
                StringUtil.copyPartialMatches(args[1], names, completions);
            } else if (args.length == 2 && args[0].equalsIgnoreCase("seat") && sender.hasPermission("shsit.admin.seat")) {
                List<String> names = new ArrayList<>();
                for (Player online : Bukkit.getOnlinePlayers()) {
                    names.add(online.getName());
                }
                StringUtil.copyPartialMatches(args[1], names, completions);
            }
            return completions;
        }
        if (args.length == 1 && command.getName().equalsIgnoreCase("sit")) {
            StringUtil.copyPartialMatches(args[0], List.of("playertoggle"), completions);
        }
        return completions;
    }
}
