package dev.sourcecore.api;

import java.util.Locale;
import java.util.UUID;

/** Canonical account identifiers shared by SourceCore modules and trusted integrations. */
public final class EconomyAccounts {
    private EconomyAccounts() {
    }

    public static String player(UUID playerId) {
        if (playerId == null) throw new IllegalArgumentException("Player UUID cannot be null.");
        return "player:" + playerId.toString().toLowerCase(Locale.ROOT);
    }

    public static String player(String playerId) {
        if (playerId == null) throw new IllegalArgumentException("Player UUID cannot be null.");
        try {
            return player(UUID.fromString(playerId.trim()));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid player UUID.", ex);
        }
    }

    public static String bank(String bankId) {
        return namespaced("bank", bankId);
    }

    public static String company(String companyId) {
        return namespaced("company", companyId);
    }

    public static String treasury() {
        return "treasury:main";
    }

    public static String escrow(String escrowId) {
        return namespaced("escrow", escrowId);
    }

    public static String custom(String namespace, String id) {
        if (namespace == null || !namespace.matches("[a-z][a-z0-9_-]{0,23}")) {
            throw new IllegalArgumentException("Invalid economy account namespace.");
        }
        return namespaced(namespace, id);
    }

    private static String namespaced(String namespace, String id) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Economy account ID cannot be blank.");
        String normalized = id.trim();
        String result = namespace + ":" + normalized;
        if (result.length() > 128 || !result.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) {
            throw new IllegalArgumentException("Invalid economy account ID.");
        }
        return result;
    }
}
