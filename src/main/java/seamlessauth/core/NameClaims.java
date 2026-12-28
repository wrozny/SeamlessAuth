package seamlessauth.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Tracks which connections are using each name. Without this, anyone could kick a logged-in player on an
 * offline-mode server just by connecting with the same name.
 */
public final class NameClaims<C> {
    private static final class Claim<C> {
        final Set<C> connections = new LinkedHashSet<>();
        C owner;
    }

    private final Map<String, Claim<C>> claims = new HashMap<>();

    /** Returns the connections that were already using the name. */
    public synchronized List<C> enter(String name, C connection) {
        Claim<C> claim = claims.computeIfAbsent(AccountStore.key(name), k -> new Claim<>());
        List<C> earlier = new ArrayList<>(claim.connections);
        claim.connections.add(connection);
        return earlier;
    }

    public synchronized Optional<C> owner(String name) {
        Claim<C> claim = claims.get(AccountStore.key(name));
        return claim == null ? Optional.empty() : Optional.ofNullable(claim.owner);
    }

    /**
     * Makes the connection the owner of its name.
     *
     * @return the other connections with this name, which must be closed, or empty if the name already has another owner
     */
    public synchronized Optional<List<C>> authenticate(String name, C connection) {
        Claim<C> claim = claims.get(AccountStore.key(name));
        if (claim == null || !claim.connections.contains(connection)
                || (claim.owner != null && claim.owner != connection)) {
            return Optional.empty();
        }
        claim.owner = connection;
        List<C> others = new ArrayList<>(claim.connections);
        others.remove(connection);
        return Optional.of(others);
    }

    public synchronized void leave(String name, C connection) {
        Claim<C> claim = claims.get(AccountStore.key(name));
        if (claim == null) {
            return;
        }
        claim.connections.remove(connection);
        if (claim.owner == connection) {
            claim.owner = null;
        }
        if (claim.connections.isEmpty()) {
            claims.remove(AccountStore.key(name));
        }
    }
}
