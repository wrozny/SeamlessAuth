package seamlessauth.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import seamlessauth.SeamlessAuth;
import seamlessauth.core.AccountStore;
import seamlessauth.core.PasswordArguments;

final class AuthCommands {
    private static final String NAME = "name";

    private AuthCommands() {}

    /** Accepts the full command text without the slash, or just its first word. */
    static boolean isAuthCommand(String command) {
        String root = command.split(" ", 2)[0];
        return root.equals("login") || root.equals("register");
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        // Greedy arguments accept every character. The word type would reject passwords with "!" or "ą".
        dispatcher.register(Commands.literal("login").requires(source -> !ServerConfig.FORCE_SEAMLESS_LOGIN.get())
                .then(Commands.argument(PasswordArguments.LOGIN, StringArgumentType.greedyString())
                        .executes(AuthCommands::login)));
        dispatcher.register(Commands.literal("register").requires(source -> !ServerConfig.FORCE_SEAMLESS_LOGIN.get())
                .then(Commands.argument(PasswordArguments.REGISTER, StringArgumentType.greedyString())
                        .executes(AuthCommands::registerAccount)));

        SuggestionProvider<CommandSourceStack> registeredNames = (context, builder) -> SharedSuggestionProvider.suggest(
                ServerAuth.INSTANCE.accounts().map(AccountStore::names).orElse(List.of()), builder);
        dispatcher.register(Commands.literal("seamlessauth")
                .requires(source -> source.hasPermission(ServerConfig.ADMIN_PERMISSION_LEVEL.get()))
                .then(Commands.literal("unlock")
                        .then(Commands.argument(NAME, StringArgumentType.word()).suggests(registeredNames)
                                .executes(AuthCommands::unlock)))
                .then(Commands.literal("info")
                        .then(Commands.argument(NAME, StringArgumentType.word()).suggests(registeredNames)
                                .executes(AuthCommands::info)))
                .then(Commands.literal("fingerprint")
                        .executes(AuthCommands::fingerprint)));
    }

    private static int login(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerAuth.INSTANCE.onChatAttempt(context.getSource().getPlayerOrException(), false,
                StringArgumentType.getString(context, PasswordArguments.LOGIN).trim());
        return 1;
    }

    private static int registerAccount(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        Optional<String> password = PasswordArguments.repeated(StringArgumentType.getString(context, PasswordArguments.REGISTER));
        if (password.isEmpty()) {
            context.getSource().sendFailure(Messages.MISMATCH.text());
            return 0;
        }
        ServerAuth.INSTANCE.onChatAttempt(context.getSource().getPlayerOrException(), true, password.get());
        return 1;
    }

    private static int unlock(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        if (ServerAuth.INSTANCE.accounts().isEmpty()) {
            return fail(source, Messages.ADMIN_INACTIVE);
        }
        String name = StringArgumentType.getString(context, NAME);
        Optional<AccountStore.Account> removed;
        try {
            removed = ServerAuth.INSTANCE.unlock(name);
        } catch (IOException e) {
            SeamlessAuth.LOGGER.error("Cannot unlock {}", name, e);
            return fail(source, Messages.INTERNAL_ERROR);
        }
        if (removed.isEmpty()) {
            return fail(source, Messages.ADMIN_UNKNOWN, name);
        }
        SeamlessAuth.LOGGER.info("{} unlocked the name {}", source.getTextName(), removed.get().name());
        source.sendSuccess(() -> Messages.ADMIN_UNLOCKED.success(removed.get().name()), true);
        return 1;
    }

    private static int info(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        Optional<AccountStore> accounts = ServerAuth.INSTANCE.accounts();
        if (accounts.isEmpty()) {
            return fail(source, Messages.ADMIN_INACTIVE);
        }
        String name = StringArgumentType.getString(context, NAME);
        Optional<AccountStore.Account> account = accounts.get().find(name);
        if (account.isEmpty()) {
            return fail(source, Messages.ADMIN_UNKNOWN, name);
        }
        source.sendSuccess(() -> Messages.ADMIN_INFO.text(account.get().name(), account.get().registeredAt()), false);
        return 1;
    }

    private static int fingerprint(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        Optional<String> fingerprint = ServerAuth.INSTANCE.fingerprint();
        if (fingerprint.isEmpty()) {
            return fail(source, Messages.ADMIN_INACTIVE);
        }
        source.sendSuccess(() -> Messages.ADMIN_FINGERPRINT.text(fingerprint.get()), false);
        return 1;
    }

    private static int fail(CommandSourceStack source, Messages message, Object... args) {
        source.sendFailure(message.text(args));
        return 0;
    }
}
