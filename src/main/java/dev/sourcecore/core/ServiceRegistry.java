package dev.sourcecore.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Registro interno de servicios tipados. Cada registro pertenece al núcleo o a un módulo,
 * y puede liberarse por propietario durante el apagado o la desactivación de un módulo.
 */
public final class ServiceRegistry {

    private final Map<Class<?>, Entry<?>> entries = new LinkedHashMap<>();

    /**
     * Registra una única instancia por tipo. Un segundo propietario no puede reemplazar
     * silenciosamente un servicio que ya está en uso.
     */
    public synchronized <T> RegistrationHandle register(Class<T> type, T service, String owner) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(service, "service");
        String normalizedOwner = Objects.requireNonNull(owner, "owner").trim();
        if (normalizedOwner.isEmpty() || !normalizedOwner.matches("[a-z0-9][a-z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("Propietario de servicio no válido: " + owner);
        }
        if (!type.isInstance(service)) {
            throw new IllegalArgumentException("La instancia no implementa el tipo de servicio " + type.getName());
        }
        Entry<?> current = entries.get(type);
        if (current != null) {
            throw new IllegalStateException("El servicio " + type.getName() + " ya está registrado por " + current.owner());
        }
        Entry<T> entry = new Entry<>(service, normalizedOwner);
        entries.put(type, entry);
        return () -> unregister(type, entry);
    }

    public synchronized <T> Optional<T> find(Class<T> type) {
        Objects.requireNonNull(type, "type");
        Entry<?> entry = entries.get(type);
        return entry == null ? Optional.empty() : Optional.of(type.cast(entry.service()));
    }

    public synchronized <T> T require(Class<T> type) {
        return find(type).orElseThrow(() ->
                new IllegalStateException("Servicio requerido no registrado: " + type.getName()));
    }

    public synchronized boolean contains(Class<?> type) {
        return entries.containsKey(Objects.requireNonNull(type, "type"));
    }

    public synchronized Optional<String> ownerOf(Class<?> type) {
        Entry<?> entry = entries.get(Objects.requireNonNull(type, "type"));
        return entry == null ? Optional.empty() : Optional.of(entry.owner());
    }

    public synchronized Set<Class<?>> registeredTypes() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(entries.keySet()));
    }

    /** Elimina todos los servicios de un módulo sin tocar los servicios de otros propietarios. */
    public synchronized int unregisterOwner(String owner) {
        String normalizedOwner = Objects.requireNonNull(owner, "owner").trim();
        int before = entries.size();
        entries.entrySet().removeIf(entry -> entry.getValue().owner().equals(normalizedOwner));
        return before - entries.size();
    }

    public synchronized void clear() {
        entries.clear();
    }

    private synchronized void unregister(Class<?> type, Entry<?> expected) {
        if (entries.get(type) == expected) {
            entries.remove(type);
        }
    }

    @FunctionalInterface
    public interface RegistrationHandle extends AutoCloseable {
        @Override
        void close();
    }

    private record Entry<T>(T service, String owner) {
    }
}
