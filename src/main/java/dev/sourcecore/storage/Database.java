package dev.sourcecore.storage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Acceso a SQLite. Todas las operaciones se serializan en un único hilo dedicado,
 * de modo que nunca se bloquea el hilo principal del servidor ni hay accesos concurrentes
 * a la conexión.
 */
public final class Database implements AutoCloseable {

    @FunctionalInterface
    public interface SqlFunction<T, R> {
        R apply(T value) throws SQLException;
    }

    private final Path file;
    private final boolean wal;
    private final int busyTimeoutMs;
    private final Logger logger;
    private final ExecutorService executor;
    private Connection connection;
    private volatile Thread workerThread;
    private volatile boolean opened;
    private volatile SQLException connectionFailure;
    private final Object submissionLock = new Object();
    private boolean openRequested;
    private volatile boolean closed;

    public Database(Path file, boolean wal, int busyTimeoutMs, Logger logger) {
        this.file = file;
        this.wal = wal;
        this.busyTimeoutMs = busyTimeoutMs;
        this.logger = logger;
        this.executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(4096), runnable -> {
                    Thread thread = new Thread(runnable, "SourceCore-SQLite");
                    thread.setDaemon(true);
                    workerThread = thread;
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
    }

    /** Abre la conexión y aplica las migraciones. Bloquea; llamar solo durante el arranque. */
    public void open() throws SQLException {
        if (Thread.currentThread() == workerThread) {
            throw new SQLException("No se puede abrir SQLite desde el hilo propietario de la conexión.");
        }
        final java.util.concurrent.Future<?> opening;
        synchronized (submissionLock) {
            if (closed) {
                throw new SQLException("La base de datos ya está cerrada.");
            }
            if (openRequested) {
                throw new SQLException("La conexión SQLite ya fue abierta o está en proceso de apertura.");
            }
            // La apertura también forma parte del ciclo de vida serializado: impide dobles conexiones
            // y evita que una apertura tardía quede detrás de la tarea de cierre.
            openRequested = true;
            try {
                opening = executor.submit(() -> {
                Files.createDirectories(file.toAbsolutePath().getParent());
                // El driver va incluido en el JAR (Shade). Se carga con el ClassLoader del plugin para que su bloque
                // estático lo registre en DriverManager aunque el ServiceLoader del sistema no vea las clases del plugin.
                try {
                    Class.forName("dev.sourcecore.lib.sqlite.JDBC", true, Database.class.getClassLoader());
                } catch (ClassNotFoundException ex) {
                    throw new SQLException("El driver SQLite aislado no está incluido en el JAR", ex);
                }
                connection = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
                connectionFailure = null;
                try (Statement st = connection.createStatement()) {
                    st.execute("PRAGMA busy_timeout=" + Math.max(100, Math.min(60_000, busyTimeoutMs)));
                    st.execute("PRAGMA foreign_keys=ON");
                    if (wal) {
                        st.execute("PRAGMA journal_mode=WAL");
                        st.execute("PRAGMA synchronous=NORMAL");
                    }
                }
                Migrations.apply(connection);
                opened = true;
                return null;
                });
            } catch (RejectedExecutionException ex) {
                throw new SQLException("No se pudo programar la apertura de SQLite porque el executor está cerrado.", ex);
            }
        }
        try {
            opening.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SQLException("Interrumpido al abrir la base de datos", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof SQLException sql) {
                throw sql;
            }
            throw new SQLException("No se pudo abrir la base de datos", cause);
        }
    }

    public <T> CompletableFuture<T> supply(SqlFunction<Connection, T> function) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (Thread.currentThread() == workerThread) {
            future.completeExceptionally(new SQLException(
                    "No se permiten operaciones SQLite anidadas desde el hilo propietario de la conexión."));
            return future;
        }
        synchronized (submissionLock) {
            if (closed) {
                future.completeExceptionally(new SQLException("La base de datos está cerrada"));
                return future;
            }
            if (!opened) {
                future.completeExceptionally(new SQLException("La base de datos todavía no se ha abierto correctamente."));
                return future;
            }
            try {
                executor.execute(() -> {
                    try {
                        SQLException broken = connectionFailure;
                        if (broken != null) {
                            future.completeExceptionally(new SQLException(
                                    "La conexión SQLite quedó inutilizable tras un fallo transaccional", broken));
                            return;
                        }
                        future.complete(function.apply(connection));
                    } catch (SQLException | RuntimeException ex) {
                        logger.log(Level.WARNING, "Error SQL: " + ex.getMessage(), ex);
                        future.completeExceptionally(ex);
                    } catch (Error error) {
                        // No ocultar errores de la VM como OutOfMemoryError o LinkageError.
                        future.completeExceptionally(error);
                        throw error;
                    }
                });
            } catch (RuntimeException ex) {
                future.completeExceptionally(ex);
            }
        }
        return future;
    }

    public CompletableFuture<Void> run(SqlFunction<Connection, Void> function) {
        return supply(function);
    }

    /** Ejecuta una operación dentro de una transacción (commit o rollback). */
    public <T> CompletableFuture<T> transaction(SqlFunction<Connection, T> function) {
        return supply(conn -> {
            boolean previous;
            try {
                previous = conn.getAutoCommit();
            } catch (SQLException ex) {
                markConnectionBroken(conn, ex);
                throw ex;
            }
            if (!previous) {
                throw new SQLException("No se permiten transacciones SQLite anidadas en la conexión compartida.");
            }
            try {
                conn.setAutoCommit(false);
            } catch (SQLException ex) {
                markConnectionBroken(conn, ex);
                throw ex;
            }
            Throwable failure = null;
            try {
                T result = function.apply(conn);
                conn.commit();
                return result;
            } catch (SQLException | RuntimeException | Error ex) {
                failure = ex;
                try {
                    conn.rollback();
                } catch (SQLException rollbackFailure) {
                    ex.addSuppressed(rollbackFailure);
                    // No se debe restaurar autoCommit tras un rollback fallido: JDBC podría confirmar cambios.
                    markConnectionBroken(conn, rollbackFailure);
                }
                throw ex;
            } finally {
                // La conexión rota ya fue cerrada y no debe volver a utilizarse.
                if (connectionFailure == null) {
                    try {
                        conn.setAutoCommit(previous);
                    } catch (SQLException restoreFailure) {
                        // Una conexión que no puede restaurar su modo transaccional no debe reutilizarse.
                        markConnectionBroken(conn, restoreFailure);
                        if (failure != null) {
                            failure.addSuppressed(restoreFailure);
                        } else {
                            throw restoreFailure;
                        }
                    }
                }
            }
        });
    }

    private void markConnectionBroken(Connection conn, SQLException failure) {
        connectionFailure = failure;
        try {
            conn.close();
        } catch (SQLException closeFailure) {
            if (closeFailure != failure) {
                failure.addSuppressed(closeFailure);
            }
        }
    }

    public Path file() {
        return file;
    }

    public boolean isClosed() {
        return closed;
    }

    /** Espera a las operaciones pendientes y cierra SQLite desde el hilo propietario de la conexión. */
    @Override
    public void close() {
        boolean closeQueued = false;
        synchronized (submissionLock) {
            if (closed) {
                return;
            }
            closed = true;
            try {
                // Se encola después de todas las operaciones aceptadas. Ninguna operación nueva puede
                // adelantarse porque supply() y close() comparten submissionLock.
                executor.execute(this::closeConnection);
                closeQueued = true;
            } catch (RejectedExecutionException ignored) {
                // Cola saturada: se cerrará tras terminar el executor, nunca en paralelo con una consulta.
            }
            executor.shutdown();
        }

        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                logger.warning("SQLite sigue drenando operaciones al apagar SourceCore; el cierre se completará en segundo plano.");
                if (!closeQueued) {
                    closeAfterTermination();
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            if (!closeQueued) {
                closeAfterTermination();
            }
        }

        // Si no se pudo encolar el cierre y el worker ya terminó, ahora es seguro cerrar desde aquí.
        if (!closeQueued && executor.isTerminated()) {
            closeConnection();
        }
    }

    private void closeAfterTermination() {
        Thread cleanup = new Thread(() -> {
            try {
                executor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            if (executor.isTerminated()) {
                closeConnection();
            }
        }, "SourceCore-SQLite-Cleanup");
        cleanup.setDaemon(true);
        cleanup.start();
    }

    private synchronized void closeConnection() {
        try {
            if (connection != null && !connection.isClosed()) {
                if (wal && connectionFailure == null) {
                    try (Statement checkpoint = connection.createStatement()) {
                        checkpoint.execute("PRAGMA wal_checkpoint(TRUNCATE)");
                    } catch (SQLException checkpointFailure) {
                        // Checkpoint failure must never prevent connection shutdown; SQLite keeps the WAL recoverable.
                        logger.log(Level.WARNING, "No se pudo completar el checkpoint WAL al cerrar SQLite.", checkpointFailure);
                    }
                }
                connection.close();
            }
        } catch (SQLException ex) {
            logger.log(Level.WARNING, "Error cerrando SQLite", ex);
        }
    }

    /** Utilidad para pruebas y diagnóstico: ¿existe el archivo? */
    public boolean exists() {
        return Files.exists(file);
    }
}
