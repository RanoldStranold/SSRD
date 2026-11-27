package net.ranold.ssrd;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.ticket.SubLevelLoadingTicket;
import dev.ryanhcode.sable.api.sublevel.ticket.SubLevelLoadingTicketType;
import dev.ryanhcode.sable.api.sublevel.ticket.SubLevelTicketInfo;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.Collection;
import java.util.UUID;

public class SSRDCommand {

    public static final SubLevelLoadingTicketType<UUID> PLAYER_FORCED = SubLevelLoadingTicketType.create(ResourceLocation.fromNamespaceAndPath("ssrd", "player_forced"), UUIDUtil.CODEC);

    private static boolean isPlayerForcedTicket(SubLevelLoadingTicket<?> ticket, UUID playerId) {
        return ticketType(ticket) == PLAYER_FORCED && playerId.equals(ticketKey(ticket));
    }

    // sable 2.0.3 has bean accessors, 2.0.5+ a record: issue 60
    public static Object ticketType(SubLevelLoadingTicket<?> ticket) {
        return ticketAccessor(ticket, "type", "getType");
    }

    public static Object ticketKey(SubLevelLoadingTicket<?> ticket) {
        return ticketAccessor(ticket, "key", "getKey");
    }

    private static Object ticketAccessor(Object ticket, String recordName, String beanName) {
        if (ticket == null) {
            return null;
        }
        try {
            try {
                return ticket.getClass().getMethod(recordName).invoke(ticket);
            } catch (NoSuchMethodException e) {
                return ticket.getClass().getMethod(beanName).invoke(ticket);
            }
        } catch (Throwable t) {
            return null;
        }
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        try {
            Class<?> subLevelArgClass = Class.forName("dev.ryanhcode.sable.api.command.SubLevelArgumentType");
            ArgumentType<?> subLevelArg = (ArgumentType<?>) subLevelArgClass.getMethod("subLevels").invoke(null);

            dispatcher.register(Commands.literal("ssrd")
                    .then(Commands.literal("forceload")
                            .then(Commands.literal("add")
                                    .then(Commands.argument("sub_levels", subLevelArg)
                                            .executes(SSRDCommand::addForceload)))
                            .then(Commands.literal("remove")
                                    .then(Commands.argument("sub_levels", subLevelArg)
                                            .executes(SSRDCommand::removeForceload)
                                            // operators: another player's tickets, offline players too. issue 63
                                            .then(Commands.argument("player", GameProfileArgument.gameProfile())
                                                    .requires(source -> source.hasPermission(2))
                                                    .executes(SSRDCommand::removeForceloadOf))))
                            .then(Commands.literal("clear")
                                    .requires(source -> source.hasPermission(2))
                                    .then(Commands.argument("sub_levels", subLevelArg)
                                            .executes(SSRDCommand::clearForceload)))
                            .then(Commands.literal("list")
                                    .executes(SSRDCommand::listForceload)
                                    .then(Commands.argument("player", GameProfileArgument.gameProfile())
                                            .requires(source -> source.hasPermission(2))
                                            .executes(SSRDCommand::listForceloadOf)))
                    )
                    .then(Commands.literal("help")
                            .executes(SSRDCommand::showHelp))
            );
        } catch (Exception e) {
            com.mojang.logging.LogUtils.getLogger().error("SSRD: Failed to register commands", e);
        }
    }

    private static int addForceload(CommandContext<CommandSourceStack> context) {
        try {
            Class<?> subLevelArgClass = Class.forName("dev.ryanhcode.sable.api.command.SubLevelArgumentType");
            Collection<?> subLevels = (Collection<?>) subLevelArgClass.getMethod("getSubLevels", CommandContext.class, String.class).invoke(null, context, "sub_levels");
            
            CommandSourceStack source = context.getSource();
            if (!source.isPlayer()) {
                source.sendFailure(Component.literal("Only players can run this command."));
                return 0;
            }
            
            ServerPlayer player = source.getPlayerOrException();
            ServerSubLevelContainer container = SubLevelContainer.getContainer(source.getLevel());
            if (container == null) return 0;
            
            int limit = source.getLevel().getGameRules().getInt(SSRDGameRules.RULE_SSRD_FORCELOAD_LIMIT);
            
            int currentForceloaded = 0;
            for (SubLevelTicketInfo info : container.getAllTickets().values()) {
                for (SubLevelLoadingTicket<?> ticket : info.tickets()) {
                    if (isPlayerForcedTicket(ticket, player.getUUID())) {
                        currentForceloaded++;
                        break;
                    }
                }
            }
            
            int added = 0;
            for (Object sl : subLevels) {
                if (sl instanceof ServerSubLevel) {
                    boolean hasTicket = false;
                    UUID uuid = (UUID) sl.getClass().getMethod("getUniqueId").invoke(sl);
                    SubLevelTicketInfo info = container.getAllTickets().get(uuid);
                    if (info != null) {
                        for (SubLevelLoadingTicket<?> ticket : info.tickets()) {
                            if (isPlayerForcedTicket(ticket, player.getUUID())) {
                                hasTicket = true;
                                break;
                            }
                        }
                    }
                    
                    if (!hasTicket) {
                        if (currentForceloaded + added >= limit) {
                            source.sendFailure(Component.literal("Unable to forceload, maximum amount of forceloaded sub levels is " + limit + " per player."));
                            break;
                        }
                        if (container.addForceLoadTicket((ServerSubLevel) sl, PLAYER_FORCED, player.getUUID())) {
                            added++;
                        }
                    }
                }
            }
            
            if (added > 0) {
                int finalAdded = added;
                int totalUsed = currentForceloaded + added;
                source.sendSuccess(() -> Component.literal("Added force-loading tickets for " + finalAdded + " sub-level(s). (" + totalUsed + "/" + limit + ")"), true);
            } else {
                source.sendFailure(Component.literal("No new tickets added."));
            }
            return added;
        } catch (Exception e) {
            context.getSource().sendFailure(Component.literal("Error: " + e.getMessage()));
            return 0;
        }
    }

    private static int removeForceload(CommandContext<CommandSourceStack> context) {
        try {
            Class<?> subLevelArgClass = Class.forName("dev.ryanhcode.sable.api.command.SubLevelArgumentType");
            Collection<?> subLevels = (Collection<?>) subLevelArgClass.getMethod("getSubLevels", CommandContext.class, String.class).invoke(null, context, "sub_levels");
            
            CommandSourceStack source = context.getSource();
            if (!source.isPlayer()) {
                source.sendFailure(Component.literal("Only players can run this command."));
                return 0;
            }
            ServerPlayer player = source.getPlayerOrException();
            ServerSubLevelContainer container = SubLevelContainer.getContainer(source.getLevel());
            if (container == null) return 0;
            
            int removed = 0;
            for (Object sl : subLevels) {
                if (sl instanceof ServerSubLevel) {
                    if (container.removeForceLoadTicket((ServerSubLevel) sl, PLAYER_FORCED, player.getUUID())) {
                        removed++;
                    }
                }
            }
            
            if (removed > 0) {
                int finalRemoved = removed;
                source.sendSuccess(() -> Component.literal("Removed force-loading tickets for " + finalRemoved + " sub-level(s)."), true);
            } else {
                source.sendFailure(Component.literal("No tickets removed."));
            }
            return removed;
        } catch (Exception e) {
            context.getSource().sendFailure(Component.literal("Error: " + e.getMessage()));
            return 0;
        }
    }

    private static Collection<?> selectedSubLevels(CommandContext<CommandSourceStack> context) throws Exception {
        Class<?> subLevelArgClass = Class.forName("dev.ryanhcode.sable.api.command.SubLevelArgumentType");
        return (Collection<?>) subLevelArgClass.getMethod("getSubLevels", CommandContext.class, String.class).invoke(null, context, "sub_levels");
    }

    /** Operator: removes the named players' tickets from the selected sub-levels. Works from the console. */
    private static int removeForceloadOf(CommandContext<CommandSourceStack> context) {
        try {
            CommandSourceStack source = context.getSource();
            ServerSubLevelContainer container = SubLevelContainer.getContainer(source.getLevel());
            if (container == null) return 0;

            int removed = 0;
            for (com.mojang.authlib.GameProfile profile : GameProfileArgument.getGameProfiles(context, "player")) {
                for (Object sl : selectedSubLevels(context)) {
                    if (sl instanceof ServerSubLevel subLevel
                            && container.removeForceLoadTicket(subLevel, PLAYER_FORCED, profile.getId())) {
                        removed++;
                    }
                }
            }
            return reportRemoved(source, removed);
        } catch (Exception e) {
            context.getSource().sendFailure(Component.literal("Error: " + e.getMessage()));
            return 0;
        }
    }

    /** Operator: removes every player's SSRD ticket from the selected sub-levels. Sable's own tickets stay. */
    private static int clearForceload(CommandContext<CommandSourceStack> context) {
        try {
            CommandSourceStack source = context.getSource();
            ServerSubLevelContainer container = SubLevelContainer.getContainer(source.getLevel());
            if (container == null) return 0;

            int removed = 0;
            for (Object sl : selectedSubLevels(context)) {
                if (!(sl instanceof ServerSubLevel subLevel)) continue;
                SubLevelTicketInfo info = container.getAllTickets().get(subLevel.getUniqueId());
                if (info == null) continue;
                // copy first: removing changes the ticket set
                java.util.List<UUID> owners = new java.util.ArrayList<>();
                for (SubLevelLoadingTicket<?> ticket : info.tickets()) {
                    if (ticketType(ticket) == PLAYER_FORCED && ticketKey(ticket) instanceof UUID owner) {
                        owners.add(owner);
                    }
                }
                for (UUID owner : owners) {
                    if (container.removeForceLoadTicket(subLevel, PLAYER_FORCED, owner)) {
                        removed++;
                    }
                }
            }
            return reportRemoved(source, removed);
        } catch (Exception e) {
            context.getSource().sendFailure(Component.literal("Error: " + e.getMessage()));
            return 0;
        }
    }

    private static int reportRemoved(CommandSourceStack source, int removed) {
        if (removed > 0) {
            source.sendSuccess(() -> Component.literal("Removed " + removed + " force-loading ticket(s)."), true);
        } else {
            source.sendFailure(Component.literal("No tickets removed."));
        }
        return removed;
    }

    /** Operator: lists the sub-levels the named players have forceloaded. */
    private static int listForceloadOf(CommandContext<CommandSourceStack> context) {
        try {
            CommandSourceStack source = context.getSource();
            ServerSubLevelContainer container = SubLevelContainer.getContainer(source.getLevel());
            if (container == null) return 0;

            int limit = source.getLevel().getGameRules().getInt(SSRDGameRules.RULE_SSRD_FORCELOAD_LIMIT);
            int total = 0;
            for (com.mojang.authlib.GameProfile profile : GameProfileArgument.getGameProfiles(context, "player")) {
                java.util.List<UUID> uuids = new java.util.ArrayList<>();
                for (var entry : container.getAllTickets().entrySet()) {
                    for (SubLevelLoadingTicket<?> ticket : entry.getValue().tickets()) {
                        if (isPlayerForcedTicket(ticket, profile.getId())) {
                            uuids.add(entry.getKey());
                            break;
                        }
                    }
                }
                int count = uuids.size();
                source.sendSuccess(() -> Component.literal("Forceloaded by " + profile.getName() + ": (" + count + "/" + limit + ")"), false);
                for (UUID uuid : uuids) {
                    source.sendSuccess(() -> Component.literal("- " + uuid), false);
                }
                total += count;
            }
            return total;
        } catch (Exception e) {
            context.getSource().sendFailure(Component.literal("Error: " + e.getMessage()));
            return 0;
        }
    }

    private static int showHelp(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();

        int forceloadLimit = SSRDGameRules.DEFAULT_FORCELOAD_LIMIT;
        int maxRenderDistance = SSRDGameRules.DEFAULT_MAX_RENDER_DISTANCE;
        boolean dedicated = false;
        if (source.getServer() != null) {
            forceloadLimit = source.getServer().getGameRules().getInt(SSRDGameRules.RULE_SSRD_FORCELOAD_LIMIT);
            maxRenderDistance = source.getServer().getGameRules().getInt(SSRDGameRules.RULE_SSRD_MAX_RENDER_DISTANCE);
            dedicated = source.getServer().isDedicatedServer();
        }

        source.sendSuccess(() -> Component.literal("§6=== SSRD Commands ==="), false);
        source.sendSuccess(() -> Component.literal("§e/ssrd forceload add <sub_levels>§r - Keeps the selected sub-levels loaded even when no players are nearby. They show up to your Sub-Level Distance. Counts toward your per-player limit."), false);
        source.sendSuccess(() -> Component.literal("§e/ssrd forceload remove <sub_levels>§r - Removes your forceload tickets from the selected sub-levels."), false);
        source.sendSuccess(() -> Component.literal("§e/ssrd forceload list§r - Lists the sub-levels you have forceloaded and your limit (used/max)."), false);
        if (source.hasPermission(2)) {
            source.sendSuccess(() -> Component.literal("§e/ssrd forceload remove <sub_levels> <player>§r - (Operator) Removes that player's forceload tickets from the selected sub-levels. Works for offline players."), false);
            source.sendSuccess(() -> Component.literal("§e/ssrd forceload clear <sub_levels>§r - (Operator) Removes every player's forceload tickets from the selected sub-levels."), false);
            source.sendSuccess(() -> Component.literal("§e/ssrd forceload list <player>§r - (Operator) Lists the sub-levels that player has forceloaded."), false);
        }
        source.sendSuccess(() -> Component.literal("§e/ssrd config§r - (Client) Opens the SSRD screen to set your physics render distance manually. Also available as a slider in Sodium's video settings."), false);

        final String forceloadLine = "§e/gamerule ssrdForceloadLimit§r - Maximum sub-levels each player can forceload. Current: §b" + forceloadLimit + "§r, Default: §7" + SSRDGameRules.DEFAULT_FORCELOAD_LIMIT;
        source.sendSuccess(() -> Component.literal("§6=== SSRD Gamerules ==="), false);
        source.sendSuccess(() -> Component.literal(forceloadLine), false);
        if (dedicated) {
            // host is never capped
            final String maxDistLine = "§e/gamerule ssrdMaxRenderDistance§r - Server-wide cap (in chunks) on the physics render distance clients can request. Current: §b" + maxRenderDistance + "§r, Default: §7" + SSRDGameRules.DEFAULT_MAX_RENDER_DISTANCE;
            source.sendSuccess(() -> Component.literal(maxDistLine), false);
        }
        return 1;
    }

    /** Hides ssrdMaxRenderDistance from /gamerule on integrated servers. */
    public static void hideMaxRenderDistanceGamerule(CommandDispatcher<CommandSourceStack> dispatcher) {
        try {
            com.mojang.brigadier.tree.CommandNode<CommandSourceStack> gamerule = dispatcher.getRoot().getChild("gamerule");
            if (gamerule == null) return;

            java.lang.reflect.Field childrenField = com.mojang.brigadier.tree.CommandNode.class.getDeclaredField("children");
            java.lang.reflect.Field literalsField = com.mojang.brigadier.tree.CommandNode.class.getDeclaredField("literals");
            childrenField.setAccessible(true);
            literalsField.setAccessible(true);
            ((java.util.Map<?, ?>) childrenField.get(gamerule)).remove("ssrdMaxRenderDistance");
            ((java.util.Map<?, ?>) literalsField.get(gamerule)).remove("ssrdMaxRenderDistance");
        } catch (Exception e) {
            com.mojang.logging.LogUtils.getLogger().warn("SSRD: Could not hide ssrdMaxRenderDistance gamerule on integrated server", e);
        }
    }

    private static int listForceload(CommandContext<CommandSourceStack> context) {
        try {
            CommandSourceStack source = context.getSource();
            if (!source.isPlayer()) {
                source.sendFailure(Component.literal("Only players can run this command."));
                return 0;
            }
            ServerPlayer player = source.getPlayerOrException();
            ServerSubLevelContainer container = SubLevelContainer.getContainer(source.getLevel());
            if (container == null) return 0;
            
            int limit = source.getLevel().getGameRules().getInt(SSRDGameRules.RULE_SSRD_FORCELOAD_LIMIT);
            java.util.List<UUID> uuids = new java.util.ArrayList<>();
            for (var entry : container.getAllTickets().entrySet()) {
                for (SubLevelLoadingTicket<?> ticket : entry.getValue().tickets()) {
                    if (isPlayerForcedTicket(ticket, player.getUUID())) {
                        uuids.add(entry.getKey());
                        break;
                    }
                }
            }
            
            int count = uuids.size();
            source.sendSuccess(() -> Component.literal("Your forceloaded sub-levels: (" + count + "/" + limit + ")"), false);
            for (UUID uuid : uuids) {
                source.sendSuccess(() -> Component.literal("- " + uuid), false);
            }
            if (count == 0) {
                source.sendSuccess(() -> Component.literal("None."), false);
            }
            return count;
        } catch (Exception e) {
            context.getSource().sendFailure(Component.literal("Error: " + e.getMessage()));
            return 0;
        }
    }
}
